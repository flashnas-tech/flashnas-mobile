import SwiftUI
import MobileClientSDK

struct AlbumCollectionCard: View {
    let collection: RemoteCollection
    let service: RemoteClientService
    let session: UUID?
    private func tile(_ node: RemoteNode) -> some View {
        RemoteFileThumbnail(node:node,service:service,session:session,fillsTile:true,compactVideo:true)
            .id([session?.uuidString ?? "",node.id,node.modified])
            .frame(maxWidth:.infinity,maxHeight:.infinity).clipped()
    }
    @ViewBuilder private var collage: some View {
        let covers = collection.covers
        switch covers.count {
        case 0:
            ZStack {
                Color.accentColor.opacity(0.1)
                Image(systemName:"rectangle.stack.fill").font(.largeTitle).foregroundStyle(Color.accentColor)
            }
        case 1: tile(covers[0])
        case 2: HStack(spacing:2) { tile(covers[0]); tile(covers[1]) }
        case 3: HStack(spacing:2) { tile(covers[0]); VStack(spacing:2) { tile(covers[1]); tile(covers[2]) } }
        default:
            VStack(spacing:2) {
                HStack(spacing:2) { tile(covers[0]); tile(covers[1]) }
                HStack(spacing:2) { tile(covers[2]); tile(covers[3]) }
            }
        }
    }
    private var summary: String {
        let format = ProductStrings.text("library.collection_album_count", tableName: "ItemCounts")
        let albums = String(format: format, locale: ProductStrings.locale, collection.count)
        return ProductStrings.text("library.collection") + " · " + albums
    }
    var body: some View {
        VStack(alignment:.leading,spacing:6) {
            Rectangle().fill(Color(uiColor:.secondarySystemBackground)).aspectRatio(1.4,contentMode:.fit)
                .overlay { collage }
                .overlay(alignment:.topLeading) {
                    Image(systemName:"rectangle.stack").font(.subheadline.weight(.semibold))
                        .foregroundStyle(.white).frame(width:26,height:26)
                        .background(.black.opacity(0.64),in:RoundedRectangle(cornerRadius:8)).padding(7)
                }
                .clipShape(RoundedRectangle(cornerRadius:9))
                .accessibilityHidden(true)
            Text(collection.name).font(.subheadline.weight(.medium)).lineLimit(2)
            Text(summary).font(.caption).foregroundStyle(.secondary)
        }.contentShape(Rectangle()).accessibilityElement(children:.combine)
    }
}

struct AlbumCollectionPresentation: Identifiable {
    let id = UUID()
    let session: UUID
    let collection: RemoteCollection?
}

struct AlbumCollectionEditor: View {
    @ObservedObject var model: RemoteTestModel
    let request: AlbumCollectionPresentation
    let saved: (RemoteCollection?) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var draft: RemoteCollectionDraft
    @State private var choices: [RemoteAlbum] = []
    @State private var loading = true
    @State private var busy = false
    @State private var loadFailed = false
    @State private var saveFailed = false
    @State private var confirmRemove = false
    @State private var retry = 0
    @State private var coverAlbum: RemoteAlbum?
    @State private var work: Task<Void,Never>?
    init(model: RemoteTestModel, request: AlbumCollectionPresentation, saved: @escaping (RemoteCollection?) -> Void) {
        self.model=model; self.request=request; self.saved=saved
        _draft=State(initialValue:RemoteCollectionDraft(request.collection))
    }
    private var selected: [RemoteAlbum] {
        let lookup = Dictionary(uniqueKeysWithValues:choices.map { ($0.id,$0) })
        return draft.members.compactMap { lookup[$0] }
    }
    private var available: [RemoteAlbum] {
        let ids = Set(draft.members)
        return choices.filter { !ids.contains($0.id) }
    }
    private var valid: Bool {
        !draft.name.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty && !busy && !loading && !loadFailed
    }
    private func save(removing: Bool) {
        guard !busy, model.account?.generation == request.session else {return}
        busy=true; saveFailed=false
        work=Task { @MainActor in
            defer { busy=false }
            do {
                let value: RemoteCollection?
                if removing, let original=request.collection {
                    try await model.service.removeCollection(original,expectedSession:request.session)
                    value=nil
                } else {
                    value=try await model.service.saveCollection(draft,expectedSession:request.session)
                }
                try Task.checkCancellation()
                guard model.account?.generation == request.session else { return }
                saved(value); dismiss()
            } catch { if !Task.isCancelled { saveFailed=true } }
        }
    }
    private func toggleMember(_ id: String) {
        draft.toggle(id)
        if draft.members.isEmpty && draft.coverID != nil { draft.automatic() }
    }
    @ViewBuilder private func albumRow(_ album: RemoteAlbum, member: Bool) -> some View {
        HStack {
            Button { toggleMember(album.id) } label: {
                HStack(spacing:12) {
                    if let cover=album.cover {
                        RemoteFileThumbnail(node:cover,service:model.service,session:request.session,fillsTile:true)
                            .frame(width:42,height:42).clipShape(RoundedRectangle(cornerRadius:6))
                    }
                    VStack(alignment:.leading) {
                        Text(album.name).lineLimit(2).foregroundStyle(.primary)
                        if !album.collectionNames.isEmpty {
                            Text(album.collectionNames).lineLimit(2).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength:2)
                    Image(systemName:member ? "minus.circle" : "plus.circle")
                }.contentShape(Rectangle()).frame(minHeight:44)
            }.buttonStyle(.borderless)
            if member {
                Menu {
                    Button("library.collection_pick_cover",systemImage:"photo") { coverAlbum=album }
                    Button("library.collection_up",systemImage:"arrow.up") { draft.move(album.id,by:-1) }
                        .disabled(draft.members.first==album.id)
                    Button("library.collection_down",systemImage:"arrow.down") { draft.move(album.id,by:1) }
                        .disabled(draft.members.last==album.id)
                    Button("library.collection_remove_member",systemImage:"minus.circle",role:.destructive) { toggleMember(album.id) }
                } label: {Image(systemName:"ellipsis.circle").frame(width:44,height:44)}
                .accessibilityLabel(Text("product.more_actions"))
            }
        }
    }
    private func coverLabel(_ title: LocalizedStringKey, symbol: String, active: Bool) -> some View {
        HStack {
            Label { Text(title).fixedSize(horizontal:false, vertical:true) } icon: {
                Image(systemName:symbol).accessibilityHidden(true)
            }
            Spacer()
            if active { Image(systemName:"checkmark").accessibilityHidden(true) }
        }.contentShape(Rectangle())
    }
    private var options: some View {
        let albums = selected
        let automatic = !draft.iconOnly && draft.coverID == nil
        let manual = draft.coverID != nil
        return Section {
            TextField("library.collection_name",text:$draft.name)
            Button { draft.automatic() } label: {
                coverLabel("library.collection_auto", symbol:"square.grid.2x2", active:automatic)
            }.accessibilityAddTraits(automatic ? .isSelected : [])
            Button { draft.icon() } label: {
                coverLabel("library.collection_icon", symbol:"rectangle.stack", active:draft.iconOnly)
            }.accessibilityAddTraits(draft.iconOnly ? .isSelected : [])
            Menu {
                ForEach(albums) { album in Button(album.name) { coverAlbum=album } }
            } label: {
                coverLabel("library.collection_pick_cover", symbol:"photo", active:manual)
            }
            .disabled(albums.isEmpty)
            .accessibilityAddTraits(manual ? .isSelected : [])
        }
    }
    var body: some View {
        NavigationStack {
            List {
                options
                if saveFailed { Text("library.collection_failed").foregroundStyle(.red) }
                if loading { ProgressView() }
                else if loadFailed {Button("library.collection_retry") {retry+=1}}
                else {
                    Section("library.collection_albums") {
                        ForEach(selected) { album in albumRow(album,member:true) }
                            .onMove { offsets, target in
                                guard let source=offsets.first, offsets.count==1 else {return}
                                draft.move(selected[source].id,by:target-source-(target>source ? 1 : 0))
                            }
                    }
                    if !available.isEmpty {
                        Section("product.my_albums") { ForEach(available) { album in albumRow(album,member:false) } }
                    }
                }
                if request.collection != nil {
                    Section { Button("library.collection_remove",role:.destructive) {confirmRemove=true} }
                }
            }.disabled(busy)
                .navigationTitle(LocalizedStringKey(request.collection == nil ? "library.new_collection" : "library.edit_collection"))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) { Button("action.cancel") {dismiss()}.disabled(busy) }
                    ToolbarItem(placement:.confirmationAction) {
                        if busy {ProgressView()} else {Button("library.collection_save") {save(removing:false)}.disabled(!valid)}
                    }
                }
                .alert("library.collection_remove",isPresented:$confirmRemove) {
                    Button("action.cancel",role:.cancel) {}
                    Button("library.collection_remove",role:.destructive) {save(removing:true)}
                } message: {Text("library.collection_remove_note")}
        }
        .sheet(item:$coverAlbum) { album in
            CollectionCoverPicker(service:model.service,session:request.session,album:album) { node in
                guard model.account?.generation == request.session, coverAlbum?.id == album.id,
                      selected.contains(where: { $0.id == album.id }) else { return }
                draft.select(node); coverAlbum=nil
            }
        }
        .task(id:retry) {
            loading=true; loadFailed=false
            do {
                if model.supportsCollections == nil {
                    let library = try await model.service.library(expectedSession:request.session)
                    guard !Task.isCancelled, model.account?.generation == request.session else { return }
                    model.supportsCollections = library.supported
                }
                guard model.supportsCollections == true else {
                    loading = false
                    loadFailed = true
                    return
                }
                choices=try await model.service.albumChoices(expectedSession:request.session)
            } catch {if !Task.isCancelled {loadFailed=true}}
            loading=false
        }
        .onChange(of:model.account?.generation) { value in if value != request.session {work?.cancel();dismiss()} }
        .onDisappear {work?.cancel()}
        .interactiveDismissDisabled(busy)
    }
}

private struct CollectionCoverPicker: View {
    let service: RemoteClientService
    let session: UUID
    let album: RemoteAlbum
    let selected: (RemoteNode) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var nodes: [RemoteNode] = []
    @State private var page = 1
    @State private var retry = 0
    @State private var more = true
    @State private var failed = false
    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns:[GridItem(.adaptive(minimum:100),spacing:3)],spacing:3) {
                    ForEach(nodes) { node in
                        Button {selected(node)} label: {
                            Color.clear.aspectRatio(1,contentMode:.fit).overlay {
                                RemoteFileThumbnail(node:node,service:service,session:session,fillsTile:true)
                            }.clipped()
                        }.accessibilityLabel(node.name)
                    }
                }
                if failed { Button("library.collection_retry") {failed=false;retry+=1} }
                else if more {
                    ProgressView().padding().task(id:"\(page)-\(retry)") {
                        do {
                            let result=try await service.albumMedia(id:album.id,page:page,expectedSession:session)
                            try Task.checkCancellation()
                            let known=Set(nodes.map(\.id))
                            nodes += result.items.filter { !known.contains($0.id) }
                            more=result.hasMore && !result.items.isEmpty
                            page+=1
                        } catch {if !Task.isCancelled {failed=true}}
                    }
                } else if nodes.isEmpty {Text("product.album_empty").foregroundStyle(.secondary)}
            }.navigationTitle(album.name).navigationBarTitleDisplayMode(.inline)
                .toolbar {ToolbarItem(placement:.cancellationAction) {Button("action.cancel") {dismiss()}}}
        }
    }
}

struct FolderAlbumRequest: Identifiable {
    let id = UUID()
    let session: UUID
    let node: RemoteNode
    var target: RemoteCollection? = nil
}

struct FolderAlbumEditor: View {
    @ObservedObject var model: RemoteTestModel
    let request: FolderAlbumRequest
    @Environment(\.dismiss) private var dismiss
    @State private var merged=true
    @State private var track=true
    @State private var visible=true
    @State private var future=true
    @State private var target=""
    @State private var draft=RemoteCollectionDraft()
    @State private var choices: [RemoteCollection]?
    @State private var loading=true
    @State private var failed=false
    @State private var busy=false
    @State private var accepted=false
    @State private var work: Task<Void,Never>?
    @State private var retry=0
    @State private var loadFailed=false
    private let create="new"
    private func submit() {
        guard !busy, model.account?.generation == request.session else {return}
        busy=true; failed=false
        work=Task { @MainActor in
            defer {busy=false}
            do {
                if target == create {
                    let new=try await model.service.saveCollection(draft,expectedSession:request.session)
                    choices?.insert(new,at:0); target=new.id
                }
                try Task.checkCancellation()
                try await model.service.importAlbumDirectory(request.node,merged:merged,track:track,visible:visible,
                    collectionID:target.isEmpty ? nil : target,future:!merged && track && !target.isEmpty && future,expectedSession:request.session)
                if model.account?.generation == request.session {accepted=true}
            } catch {if !Task.isCancelled {failed=true}}
        }
    }
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(request.node.name).font(.headline)
                    Picker("library.folder_album",selection:$merged) {
                        Text("library.album_merge").tag(true)
                        Text("library.album_split").tag(false)
                    }.pickerStyle(.inline).labelsHidden()
                    Toggle("library.album_auto_track",isOn:$track)
                    Toggle("library.album_show_in_all",isOn:$visible)
                }
                if loading { ProgressView() }
                else if loadFailed {Button("library.collection_retry") {retry+=1}}
                else if let choices {
                    Section {
                        Picker("library.collection",selection:$target) {
                            Text("library.collection_no_target").tag("")
                            Text("library.collection_create_here").tag(create)
                            ForEach(choices) {item in Text(item.name).tag(item.id)}
                        }
                        if target==create {TextField("library.collection_name",text:$draft.name)}
                        if !target.isEmpty && !merged && track {
                            Toggle("library.collection_add_future",isOn:$future)
                        }
                    }
                }
                if failed {Text("library.collection_failed").foregroundStyle(.red)}
            }.disabled(busy)
                .navigationTitle("library.folder_album").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) {Button("action.cancel") {dismiss()}.disabled(busy)}
                    ToolbarItem(placement:.confirmationAction) {
                        if busy {ProgressView()} else {
                            Button("action.done") {submit()}
                                .disabled(loading || loadFailed || (target==create && draft.name.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty))
                        }
                    }
                }
                .alert("library.folder_album_accepted",isPresented:$accepted) {Button("action.done") {dismiss()}}
        }.task(id:retry) {
            loading=true; loadFailed=false
            do {
                let result=try await model.service.library(expectedSession:request.session)
                if let desired=request.target, !result.collections.contains(where:{$0.id==desired.id}) {
                    loadFailed=true
                } else {
                    target=request.target?.id ?? ""
                    choices=result.supported ? result.collections : nil
                    draft.name=request.node.name
                }
            } catch {if !Task.isCancelled {loadFailed=true}}
            loading=false
        }
        .interactiveDismissDisabled(busy)
        .onChange(of:model.account?.generation) { value in if value != request.session {work?.cancel();dismiss()} }
        .onDisappear { work?.cancel() }
    }
}
