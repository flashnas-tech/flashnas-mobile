package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/syncthing/syncthing/lib/config"
	"github.com/syncthing/syncthing/lib/events"
	"github.com/syncthing/syncthing/lib/locations"
	"github.com/syncthing/syncthing/lib/protocol"
	"github.com/syncthing/syncthing/lib/svcutil"
	"github.com/syncthing/syncthing/lib/syncthing"
)

const syncMaxPayload = 4 * 1024 * 1024
const syncLockedUser = "internal-api-only"
const syncLockedPassword = "$2b$99$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

var syncPhase atomic.Uint32

type syncCode int32

const (
	syncOK syncCode = iota
	syncArgument
	syncBusy
	syncStale
	syncUnavailable
	syncRequestFailed
	syncTooLarge
	syncEnvironment
)

// Protects upstream's process-global locations and serializes stop against calls.
// No caller may replace an owner until every old service and database is closed.
var syncOwner = struct {
	sync.Mutex
	next   uint64
	engine *mobileSyncEngine
}{}

type mobileSyncEngine struct {
	handle        uint64
	id            protocol.DeviceID
	app           *syncthing.App
	key, address  string
	client        *http.Client
	cancel        context.CancelFunc
	workers       sync.WaitGroup
	publicNetwork bool
}

type syncControlRequest struct {
	Method string            `json:"method"`
	Path   string            `json:"path"`
	Query  map[string]string `json:"query,omitempty"`
	Body   json.RawMessage   `json:"body,omitempty"`
}

func decodeSyncJSON(data []byte, out any) error {
	d := json.NewDecoder(bytes.NewReader(data))
	d.DisallowUnknownFields()
	if err := d.Decode(out); err != nil {
		return err
	}
	if d.Decode(new(any)) != io.EOF {
		return errors.New("trailing JSON")
	}
	return nil
}

func startMobileSync(root string, publicNetwork bool) ([]byte, syncCode) {
	syncOwner.Lock()
	defer syncOwner.Unlock()
	if syncOwner.engine != nil {
		return nil, syncBusy
	}
	syncPhase.Store(1)
	started := false
	defer func() {
		if !started {
			syncPhase.Store(11)
		}
	}()
	if !filepath.IsAbs(root) || strings.ContainsRune(root, 0) {
		return nil, syncArgument
	}
	// Embedded engines cannot safely unset process environment for other libraries.
	for _, value := range os.Environ() {
		name, _, _ := strings.Cut(value, "=")
		if strings.HasPrefix(strings.ToUpper(name), "ST") {
			return nil, syncEnvironment
		}
	}
	info, err := os.Stat(root)
	if err != nil || !info.IsDir() {
		return nil, syncArgument
	}
	conf, data := filepath.Join(root, "config"), filepath.Join(root, "data")
	for _, dir := range []string{conf, data} {
		if info, err := os.Lstat(dir); err == nil && (info.Mode()&os.ModeSymlink != 0 || !info.IsDir()) {
			return nil, syncArgument
		} else if err != nil && !os.IsNotExist(err) {
			return nil, syncUnavailable
		}
		if err := os.MkdirAll(dir, 0700); err != nil {
			return nil, syncUnavailable
		}
	}
	if locations.SetBaseDir(locations.ConfigBaseDir, conf) != nil || locations.SetBaseDir(locations.DataBaseDir, data) != nil {
		return nil, syncUnavailable
	}
	syncPhase.Store(2)
	cert, err := loadMobileSyncIdentity(conf, data)
	if err != nil {
		return nil, syncUnavailable
	}
	key := make([]byte, 32)
	if _, err := rand.Read(key); err != nil {
		return nil, syncUnavailable
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return nil, syncUnavailable
	}
	e := &mobileSyncEngine{id: protocol.NewDeviceID(cert.Certificate[0]), key: hex.EncodeToString(key), address: listener.Addr().String(), publicNetwork: publicNetwork}
	_ = listener.Close()
	// Proxy environment and redirects must never carry the internal key elsewhere.
	e.client = &http.Client{Timeout: 15 * time.Second, Transport: &http.Transport{Proxy: nil}, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	syncPhase.Store(3)
	cfg := config.New(e.id)
	configFile := filepath.Join(conf, "config.xml")
	if input, err := os.Open(configFile); err == nil {
		var version int
		cfg, version, err = config.ReadXML(input, e.id)
		_ = input.Close()
		if err != nil || version > config.CurrentVersion {
			return nil, syncUnavailable
		}
	} else if !os.IsNotExist(err) {
		return nil, syncUnavailable
	}
	self := cfg.Defaults.Device.Copy()
	self.DeviceID = e.id
	self.Name = ""
	cfg.Devices = []config.DeviceConfiguration{self}
	for i := range cfg.Folders {
		cfg.Folders[i].Paused = true
		cfg.Folders[i].Devices = []config.FolderDeviceConfiguration{{DeviceID: e.id}}
	}
	e.harden(&cfg)
	ctx, cancel := context.WithCancel(context.Background())
	e.cancel = cancel
	logger := events.NewLogger()
	wrapper := config.Wrap(configFile, cfg, e.id, logger)
	if wrapper.Save() != nil {
		cancel()
		return nil, syncUnavailable
	}
	e.workers.Add(2)
	go func() { defer e.workers.Done(); _ = logger.Serve(ctx) }()
	go func() { defer e.workers.Done(); _ = wrapper.Serve(ctx) }()
	syncPhase.Store(4)
	db, err := syncthing.OpenDatabase(locations.Get(locations.Database), 30*24*time.Hour)
	if err != nil {
		e.close()
		return nil, syncUnavailable
	}
	syncPhase.Store(5)
	app, err := syncthing.New(wrapper, db, logger, cert, syncthing.Options{NoUpgrade: true, DBMaintenanceInterval: 24 * time.Hour})
	if err != nil {
		_ = db.Close()
		e.close()
		return nil, syncUnavailable
	}
	e.app = app
	syncPhase.Store(6)
	if app.Start() != nil {
		e.close()
		return nil, syncUnavailable
	}
	// The API binds asynchronously. Verify identity and authentication before use;
	// a competing process taking the reserved port can never become our owner.
	syncPhase.Store(7)
	deadline := time.Now().Add(15 * time.Second)
	ready := false
	for time.Now().Before(deadline) {
		body, code := e.call("GET", "system/status", nil, nil)
		var status struct {
			ID string `json:"myID"`
		}
		if code == syncOK && json.Unmarshal(body, &status) == nil && status.ID == e.id.String() {
			ready = true
			break
		}
		if app.Error() != nil {
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	syncPhase.Store(8)
	if !ready || !e.verifyBoundary() {
		e.close()
		return nil, syncUnavailable
	}
	syncOwner.next++
	if syncOwner.next == 0 {
		syncOwner.next++
	}
	e.handle = syncOwner.next
	syncOwner.engine = e
	started = true
	syncPhase.Store(9)
	result, _ := json.Marshal(map[string]any{"handle": e.handle, "deviceId": e.id.String()})
	return result, syncOK
}

// Upstream regenerates on any load error; an embedded owner must fail closed
// instead of silently replacing the certificate for an existing enrollment.
func loadMobileSyncIdentity(conf, data string) (tls.Certificate, error) {
	certPath, keyPath := filepath.Join(conf, "cert.pem"), filepath.Join(conf, "key.pem")
	_, certErr := os.Lstat(certPath)
	_, keyErr := os.Lstat(keyPath)
	if os.IsNotExist(certErr) && os.IsNotExist(keyErr) {
		entries, err := os.ReadDir(data)
		_, configErr := os.Stat(filepath.Join(conf, "config.xml"))
		if err != nil || len(entries) != 0 || !os.IsNotExist(configErr) {
			return tls.Certificate{}, errors.New("identity missing")
		}
		return syncthing.GenerateCertificate(certPath, keyPath)
	}
	if certErr != nil || keyErr != nil {
		return tls.Certificate{}, errors.New("identity incomplete")
	}
	for _, path := range []string{certPath, keyPath} {
		info, err := os.Lstat(path)
		if err != nil || !info.Mode().IsRegular() {
			return tls.Certificate{}, errors.New("identity invalid")
		}
	}
	return tls.LoadX509KeyPair(certPath, keyPath)
}

func (e *mobileSyncEngine) harden(cfg *config.Configuration) {
	cfg.GUI = config.GUIConfiguration{Enabled: true, RawAddress: e.address, User: syncLockedUser, Password: syncLockedPassword, APIKey: e.key, AuthMode: config.AuthModeStatic}
	cfg.Options.StartBrowser = false
	cfg.Options.URAccepted = -1
	cfg.Options.CREnabled = false
	cfg.Options.AutoUpgradeIntervalH = 0
	cfg.Options.UpgradeToPreReleases = false
	cfg.Options.SetLowPriority = false
	// Mobile ports are ephemeral; shared peer discovery supplies current addresses.
	cfg.Options.RawListenAddresses = []string{"tcp://0.0.0.0:0", "quic://0.0.0.0:0", "dynamic+https://relays.syncthing.net/endpoint"}
	cfg.Options.GlobalAnnEnabled = e.publicNetwork
	cfg.Options.LocalAnnEnabled = e.publicNetwork
	cfg.Options.RelaysEnabled = e.publicNetwork
	cfg.Options.NATEnabled = e.publicNetwork
	if !e.publicNetwork {
		cfg.Options.RawListenAddresses = []string{"tcp://127.0.0.1:0"}
	}
	for i := range cfg.Devices {
		cfg.Devices[i].Introducer = false
		cfg.Devices[i].AutoAcceptFolders = false
	}
	cfg.Defaults.Device.Introducer = false
	cfg.Defaults.Device.AutoAcceptFolders = false
}

func (e *mobileSyncEngine) close() {
	syncPhase.Store(10)
	if e.app != nil {
		e.app.Stop(svcutil.ExitSuccess)
	}
	if e.cancel != nil {
		e.cancel()
	}
	e.workers.Wait()
	e.client.CloseIdleConnections()
	syncPhase.Store(0)
}

func stopMobileSync(handle uint64) syncCode {
	syncOwner.Lock()
	defer syncOwner.Unlock()
	e := syncOwner.engine
	if e == nil || e.handle != handle {
		return syncStale
	}
	e.close()
	syncOwner.engine = nil
	return syncOK
}

var syncFolderPattern = regexp.MustCompile(`^[A-Za-z0-9_-]{1,128}$`)

func validateSyncRequest(r syncControlRequest) bool {
	keys := []string{}
	switch r.Method + " " + r.Path {
	case "GET config", "GET config/restart-required", "GET system/connections":
	case "GET db/status", "POST db/scan":
		keys = []string{"folder"}
	case "GET db/completion":
		keys = []string{"folder", "device"}
	case "PUT config":
		return len(r.Query) == 0 && len(r.Body) > 0 && r.Body[0] == '{'
	default:
		return false
	}
	if len(r.Body) != 0 || len(r.Query) != len(keys) {
		return false
	}
	for _, key := range keys {
		value := r.Query[key]
		if key == "folder" && !syncFolderPattern.MatchString(value) {
			return false
		}
		if key == "device" {
			if _, err := protocol.DeviceIDFromString(value); err != nil || value == "" {
				return false
			}
		}
	}
	return true
}

func requestMobileSync(handle uint64, input []byte) ([]byte, syncCode) {
	if len(input) > syncMaxPayload {
		return nil, syncTooLarge
	}
	var r syncControlRequest
	if decodeSyncJSON(input, &r) != nil || !validateSyncRequest(r) {
		return nil, syncArgument
	}
	syncOwner.Lock()
	defer syncOwner.Unlock()
	e := syncOwner.engine
	if e == nil || e.handle != handle {
		return nil, syncStale
	}
	if r.Method == "PUT" {
		var cfg config.Configuration
		if json.Unmarshal(r.Body, &cfg) != nil {
			return nil, syncArgument
		}
		e.harden(&cfg)
		r.Body, _ = json.Marshal(cfg)
	}
	body, code := e.call(r.Method, r.Path, r.Query, r.Body)
	if code != syncOK {
		return nil, code
	}
	if r.Method == "GET" && r.Path == "config" {
		var cfg config.Configuration
		if json.Unmarshal(body, &cfg) != nil {
			return nil, syncRequestFailed
		}
		// The platform gets defaults and folder data, never the management secret.
		cfg.GUI = config.GUIConfiguration{}
		body, _ = json.Marshal(cfg)
	}
	return body, syncOK
}

func (e *mobileSyncEngine) call(method, path string, query map[string]string, body []byte) ([]byte, syncCode) {
	u := url.URL{Scheme: "http", Host: e.address, Path: "/rest/" + path}
	q := url.Values{}
	for k, v := range query {
		q.Set(k, v)
	}
	u.RawQuery = q.Encode()
	req, err := http.NewRequest(method, u.String(), bytes.NewReader(body))
	if err != nil {
		return nil, syncArgument
	}
	req.Header.Set("X-API-Key", e.key)
	req.Header.Set("Content-Type", "application/json")
	response, err := e.client.Do(req)
	if err != nil {
		return nil, syncRequestFailed
	}
	defer response.Body.Close()
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		return nil, syncRequestFailed
	}
	data, err := io.ReadAll(io.LimitReader(response.Body, syncMaxPayload+1))
	if err != nil {
		return nil, syncRequestFailed
	}
	if len(data) > syncMaxPayload {
		return nil, syncTooLarge
	}
	if len(bytes.TrimSpace(data)) == 0 {
		data = []byte("{}")
	}
	return data, syncOK
}

func (e *mobileSyncEngine) verifyBoundary() bool {
	for i := 0; i < 4; i++ {
		req, _ := http.NewRequest("GET", "http://"+e.address+"/rest/config", nil)
		switch i {
		case 1:
			req.Header.Set("X-API-Key", "invalid-probe-key")
		case 2:
			req.SetBasicAuth(syncLockedUser, syncLockedPassword)
		case 3:
			req.Header.Set("X-API-Key", e.key)
			req.Host = "untrusted.invalid"
		}
		res, err := e.client.Do(req)
		if err != nil {
			return false
		}
		_ = res.Body.Close()
		if res.StatusCode != 401 && res.StatusCode != 403 {
			return false
		}
	}
	return true
}
