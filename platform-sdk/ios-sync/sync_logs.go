package main

import (
	"context"
	"encoding/json"
	"log/slog"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
)

// This handler never formats upstream messages or arbitrary values. Code locations
// remain useful against the pinned sources without retaining user metadata.
type mobileLogKey struct {
	Level  string `json:"level"`
	Source string `json:"source"`
	Event  string `json:"event"`
	Kind   string `json:"kind"`
}
type mobileLogRow struct {
	mobileLogKey
	Count uint64 `json:"count"`
}

var mobileLogs = struct {
	sync.Mutex
	rows     []mobileLogRow
	overflow uint64
}{}

type mobileLogHandler struct{ kind string }

func init() { slog.SetDefault(slog.New(mobileLogHandler{})) }
func (h mobileLogHandler) Enabled(_ context.Context, level slog.Level) bool {
	return level >= slog.LevelInfo
}
func (h mobileLogHandler) WithGroup(_ string) slog.Handler { return h }
func (h mobileLogHandler) WithAttrs(attrs []slog.Attr) slog.Handler {
	for _, a := range attrs {
		if kind := mobileAttrKind(a, 0); kind != "" {
			h.kind = kind
		}
	}
	return h
}
func mobileAttrKind(a slog.Attr, depth int) string {
	if depth > 4 {
		return ""
	}
	if a.Value.Kind() == slog.KindGroup {
		for _, child := range a.Value.Group() {
			if kind := mobileAttrKind(child, depth+1); kind != "" {
				return kind
			}
		}
	}
	if a.Key == "error" {
		if a.Value.Kind() == slog.KindAny {
			return mobileErrorKind(a.Value.Any(), 0)
		}
		return "other"
	}
	return ""
}
func mobileErrorKind(value any, depth int) string {
	if depth > 4 {
		return "other"
	}
	switch e := value.(type) {
	case *os.PathError:
		if e != nil {
			return mobileErrorKind(e.Err, depth+1)
		}
	case *os.SyscallError:
		if e != nil {
			return mobileErrorKind(e.Err, depth+1)
		}
	case *net.OpError:
		if e != nil {
			return mobileErrorKind(e.Err, depth+1)
		}
	case *url.Error:
		if e != nil {
			return mobileErrorKind(e.Err, depth+1)
		}
	case syscall.Errno:
		switch e {
		case syscall.EACCES, syscall.EPERM:
			return "permission"
		case syscall.ENOSPC:
			return "no_space"
		case syscall.ENOENT:
			return "missing"
		case syscall.EROFS:
			return "read_only"
		case syscall.ETIMEDOUT:
			return "timeout"
		case syscall.ECONNREFUSED:
			return "refused"
		case syscall.ECONNRESET:
			return "reset"
		case syscall.ENETUNREACH, syscall.EHOSTUNREACH:
			return "unreachable"
		}
	}
	return "other"
}
func (h mobileLogHandler) Handle(_ context.Context, r slog.Record) error {
	if r.Level < slog.LevelInfo {
		return nil
	}
	key := mobileLogKey{Level: "INFO", Source: "unknown", Event: "upstream", Kind: h.kind}
	if r.Level >= slog.LevelError {
		key.Level = "ERROR"
	} else if r.Level >= slog.LevelWarn {
		key.Level = "WARN"
	}
	if fn := runtime.FuncForPC(r.PC); fn != nil {
		name := fn.Name()
		if strings.HasPrefix(name, "github.com/syncthing/syncthing/") || strings.HasPrefix(name, "github.com/tailscale/") {
			file, line := fn.FileLine(r.PC)
			key.Source = filepath.Base(file) + ":" + strconv.Itoa(line)
		}
	}
	switch r.Message {
	case "Exiting":
		key.Event = "stopped"
	case "Loaded configuration":
		key.Event = "configured"
	case "Failed to start API":
		key.Event = "control_start_failed"
	case "Database failed to stop within 10s":
		key.Event = "database_stop_timeout"
	case "Established secure connection":
		key.Event = "connected"
	case "Connection closed":
		key.Event = "disconnected"
	}
	r.Attrs(func(a slog.Attr) bool {
		if kind := mobileAttrKind(a, 0); kind != "" {
			key.Kind = kind
		}
		return true
	})
	mobileLogs.Lock()
	defer mobileLogs.Unlock()
	for i := range mobileLogs.rows {
		if mobileLogs.rows[i].mobileLogKey == key {
			mobileLogs.rows[i].Count++
			return nil
		}
	}
	if len(mobileLogs.rows) < 128 {
		mobileLogs.rows = append(mobileLogs.rows, mobileLogRow{key, 1})
	} else {
		mobileLogs.overflow++
	}
	return nil
}
func drainMobileLogs() []byte {
	mobileLogs.Lock()
	defer mobileLogs.Unlock()
	rows := mobileLogs.rows
	if rows == nil {
		rows = []mobileLogRow{}
	}
	data, _ := json.Marshal(struct {
		Rows     []mobileLogRow `json:"rows"`
		Overflow uint64         `json:"overflow"`
	}{rows, mobileLogs.overflow})
	mobileLogs.rows = nil
	mobileLogs.overflow = 0
	return data
}
