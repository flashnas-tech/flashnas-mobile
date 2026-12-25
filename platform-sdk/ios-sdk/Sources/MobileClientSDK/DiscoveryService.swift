import Foundation
import Combine
import CoreLocation
import NetworkExtension
import MobileShared

public struct DiscoveredService: Identifiable {
    public let id: String
    public let name: String
    public let candidate: ServiceCandidate
}

/// ObservableObject adapts KMP state to SwiftUI; discovery and network monitoring live in iosMain.
@MainActor
public final class DiscoveryService: NSObject, ObservableObject, CLLocationManagerDelegate {
    @Published public private(set) var services: [DiscoveredService] = []
    @Published public private(set) var browsing = false
    @Published public private(set) var status = "discovery.idle"
    @Published public private(set) var network = "network.unknown"
    @Published public private(set) var networkGeneration = "initial"
    @Published public private(set) var wifiName: String?
    @Published public private(set) var wifiNameStatus = "unavailable"
    private let location = CLLocationManager()
    private var wifiReadGeneration = UUID()
    public func refreshWifiName(request: Bool = false) {
        let generation=UUID(); wifiReadGeneration=generation; wifiName=nil
        guard network == "network.wifi" else {wifiNameStatus="unavailable";return}
        guard CLLocationManager.locationServicesEnabled() else {wifiNameStatus="disabled";return}
        let status=location.authorizationStatus
        guard status == .authorizedWhenInUse || status == .authorizedAlways else {
            wifiNameStatus = status == .notDetermined ? "permission" : "denied"
            if request && status == .notDetermined {location.requestWhenInUseAuthorization()}
            return
        }
        guard location.accuracyAuthorization == .fullAccuracy else {wifiNameStatus="denied";return}
        wifiNameStatus="unavailable"
        NEHotspotNetwork.fetchCurrent { [weak self] value in
            Task { @MainActor in
                guard let self,self.wifiReadGeneration==generation,self.network=="network.wifi" else {return}
                self.wifiName=value?.ssid;self.wifiNameStatus=value == nil ? "unavailable" : "available"
            }
        }
    }
    nonisolated public func locationManagerDidChangeAuthorization(_ manager:CLLocationManager) {
        Task { @MainActor [weak self] in self?.refreshWifiName() }
    }
    private let backend: IosDiscovery
    private let configuration: MobileClientConfiguration
    private var observation: Task<Void, Never>?
    init(backend: IosDiscovery, configuration: MobileClientConfiguration) {
        self.backend = backend
        self.configuration = configuration
        super.init()
        location.delegate=self
    }
    private func observe() {
        guard observation == nil else { return }
        let backend = backend
        observation = Task { [weak self] in
            for await state in backend.state {
                guard !Task.isCancelled else { return }
                self?.apply(state)
            }
        }
    }
    private func apply(_ state: IosDiscoveryState) {
        services = state.services.map { DiscoveredService(id: $0.id, name: $0.name, candidate: ServiceCandidate($0.candidate)) }
        browsing = state.browsing; status = state.status; network = state.network
        if networkGeneration != state.networkGeneration { networkGeneration = state.networkGeneration }
        refreshWifiName()
    }
    public func observeNetwork() { observe(); backend.observeNetwork() }
    public func start() {
        observe()
        do { backend.start(serviceType: try configuration.brand().serviceType); apply(backend.current()) }
        catch { backend.stop(); status = "error.brand_missing" }
    }
    public func stop() { backend.stop(); apply(backend.current()) }
    public func background() {
        backend.background(); apply(backend.current())
        observation?.cancel(); observation = nil
    }
    func close() { background(); backend.close() }
    deinit { observation?.cancel() }
}
