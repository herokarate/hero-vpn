// Command cabi is the c-shared entry point: package main with the C ABI
// declared in include/herotuic.h, plus (on Android) the JNI glue in
// jni.c binding com.auravpn.app.tuic.TuicNative.
//
// Build (Android): see scripts/build-android.sh
// Build (Linux, for vet/loopback): go build ./cabi
package main

/*
#include <stdlib.h>

typedef int (*hero_tuic_protect_fn)(int fd, void *ctx);

static int hero_call_protect(hero_tuic_protect_fn fn, void *ctx, int fd) {
	if (fn == NULL) return 1;
	return fn(fd, ctx);
}
*/
import "C"

import (
	"encoding/json"
	"strings"
	"sync"
	"unsafe"

	"github.com/herokarate/hero-vpn/tuic-core/core"
)

var (
	mu     sync.Mutex
	engine *core.Engine
)

// scrub removes credential material from an error string before it crosses
// into Kotlin/UI/logs. Belt and braces: core errors already avoid echoing
// the UUID/password, but upstream errors are not under our control.
func scrub(msg string, cfg *core.Config) string {
	if cfg != nil {
		for _, secret := range []string{cfg.Password, cfg.UUID, strings.ReplaceAll(cfg.UUID, "-", "")} {
			if len(secret) >= 4 {
				msg = strings.ReplaceAll(msg, secret, "***")
			}
		}
	}
	return msg
}

//export hero_tuic_start
func hero_tuic_start(configJSON *C.char, protect C.hero_tuic_protect_fn, protectCtx unsafe.Pointer) *C.char {
	if configJSON == nil {
		return C.CString("configJson is null")
	}
	var cfg core.Config
	dec := json.NewDecoder(strings.NewReader(C.GoString(configJSON)))
	if err := dec.Decode(&cfg); err != nil {
		return C.CString("invalid config json: " + err.Error())
	}
	var protectFn core.ProtectFunc
	if protect != nil {
		fn, ctx := protect, protectCtx
		protectFn = func(fd int) bool {
			return C.hero_call_protect(fn, ctx, C.int(fd)) != 0
		}
	}

	mu.Lock()
	defer mu.Unlock()
	if engine != nil { // restart semantics
		engine.Stop()
		engine = nil
	}
	eng, err := core.Start(cfg, protectFn)
	if err != nil {
		return C.CString(scrub(err.Error(), &cfg))
	}
	engine = eng
	return nil
}

//export hero_tuic_stop
func hero_tuic_stop() {
	mu.Lock()
	defer mu.Unlock()
	if engine != nil {
		engine.Stop()
		engine = nil
	}
}

//export hero_tuic_status
func hero_tuic_status() *C.char {
	mu.Lock()
	eng := engine
	mu.Unlock()
	var st core.Status
	if eng == nil {
		st = core.Status{Running: false, State: "stopped", Version: core.Version}
	} else {
		st = eng.Status()
	}
	data, err := json.Marshal(st)
	if err != nil { // cannot happen for this struct; keep the ABI total
		return C.CString(`{"running":false,"state":"error","version":"` + core.Version + `"}`)
	}
	return C.CString(string(data))
}

var (
	versionOnce sync.Once
	versionStr  *C.char
)

//export hero_tuic_version
func hero_tuic_version() *C.char {
	// Allocated once, never freed: callers must not free this (herotuic.h).
	versionOnce.Do(func() { versionStr = C.CString(core.Version) })
	return versionStr
}

//export hero_tuic_free
func hero_tuic_free(p *C.char) {
	C.free(unsafe.Pointer(p))
}

func main() {}
