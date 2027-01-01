package main

import (
	"errors"
	"fmt"
	"net/url"
	"path/filepath"
	"runtime"
	"syscall"
	"time"
	"unsafe"

	"github.com/wailsapp/go-webview2/pkg/combridge"
	"github.com/wailsapp/go-webview2/webviewloader"
	"golang.org/x/sys/windows"
)

const (
	wmMove           = 0x0003
	wmSize           = 0x0005
	wmClose          = 0x0010
	wmDestroy        = 0x0002
	wmStartupTimeout = 0x8001
)

// These slots follow the WebView2 SDK's IUnknown-based COM interfaces.
// Keeping the small set of methods here uses the native pointer and BOOL ABI.
const (
	comAddRef  = 1
	comRelease = 2

	environmentCreateController = 3

	controllerSetVisible        = 4
	controllerSetBounds         = 6
	controllerNotifyParentMoved = 23
	controllerClose             = 24
	controllerGetWebView        = 25

	viewGetSettings           = 3
	viewNavigate              = 5
	viewAddNavigationStarting = 7
	viewAddNewWindowRequested = 44

	settingsSetWebMessages = 6
	settingsSetDevTools    = 12
	settingsSetHostObjects = 16

	navigationGetURI    = 3
	navigationSetCancel = 8
	popupSetHandled     = 6
)

type comObject struct {
	vtable *[64]uintptr
}

//go:uintptrescapes
func (o *comObject) call(slot int, args ...uintptr) uintptr {
	call := append([]uintptr{uintptr(unsafe.Pointer(o))}, args...)
	result, _, _ := syscall.SyscallN(o.vtable[slot], call...)
	runtime.KeepAlive(o)
	return result
}

type windowRect struct {
	Left, Top, Right, Bottom int32
}

var (
	getClientRect = user32.NewProc("GetClientRect")
	destroyWindow = user32.NewProc("DestroyWindow")
	postMessage   = user32.NewProc("PostMessageW")
)

type windowClass struct {
	Style                              uint32
	Proc                               uintptr
	ClassExtra, WindowExtra            int32
	Instance, Icon, Cursor, Background uintptr
	Menu, Name                         *uint16
}

type windowMessage struct {
	Hwnd           uintptr
	Message        uint32
	WParam, LParam uintptr
	Time           uint32
	X, Y           int32
	Private        uint32
}

type desktopWindow struct {
	hwnd       uintptr
	address    string
	origin     *url.URL
	controller *comObject
	closing    bool
	err        error
}

func openDesktop(address, stateDir string, quit <-chan struct{}, shutdown func()) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	defer shutdown()

	// WebView2 and the Win32 message loop must share a single-threaded COM apartment.
	hr, _, _ := ole32.NewProc("CoInitializeEx").Call(0, 2)
	if int32(hr) < 0 {
		return fmt.Errorf("Could not initialize the Windows app window: %w", syscall.Errno(hr))
	}
	defer ole32.NewProc("CoUninitialize").Call()

	version, err := webviewloader.GetAvailableCoreWebView2BrowserVersionString("")
	if err != nil || version == "" {
		return errors.New("MyPhoneLink needs the Microsoft Edge WebView2 Runtime. Run MyPhoneLink Windows Setup to install it")
	}
	origin, err := url.Parse(address)
	if err != nil {
		return err
	}
	window := &desktopWindow{address: address, origin: origin}
	if err := window.create(); err != nil {
		return err
	}
	defer func() {
		if !window.closing {
			destroyWindow.Call(window.hwnd)
		}
	}()
	// Keep the window handle immutable for the shutdown and timer callbacks.
	hwnd := window.hwnd
	finished := make(chan struct{})
	defer close(finished)
	go func() {
		select {
		case <-quit:
			postMessage.Call(hwnd, wmClose, 0, 0)
		case <-finished:
		}
	}()
	timer := time.AfterFunc(30*time.Second, func() { postMessage.Call(hwnd, wmStartupTimeout, 0, 0) })
	defer timer.Stop()

	err = webviewloader.CreateCoreWebView2EnvironmentWithOptions(window,
		webviewloader.WithUserDataFolder(filepath.Join(stateDir, "WebView2")))
	if err != nil {
		return fmt.Errorf("Could not start the MyPhoneLink window: %w", err)
	}
	return window.run()
}

func (w *desktopWindow) create() error {
	instance, _, _ := kernel32.NewProc("GetModuleHandleW").Call(0)
	cursor, _, _ := user32.NewProc("LoadCursorW").Call(0, 32512)
	icon, _, _ := user32.NewProc("LoadIconW").Call(instance, 1)
	if icon == 0 {
		icon, _, _ = user32.NewProc("LoadIconW").Call(0, 32512)
	}
	className := windows.StringToUTF16Ptr("MyPhoneLinkWindow")
	wc := windowClass{
		Proc: windows.NewCallback(w.handleMessage), Instance: instance,
		Icon: icon, Cursor: cursor, Background: 6, Name: className,
	}
	atom, _, err := user32.NewProc("RegisterClassW").Call(uintptr(unsafe.Pointer(&wc)))
	if atom == 0 {
		return fmt.Errorf("Could not register the MyPhoneLink window: %w", err)
	}
	title := windows.StringToUTF16Ptr("MyPhoneLink")
	const defaultPosition = 0x80000000
	w.hwnd, _, err = user32.NewProc("CreateWindowExW").Call(0,
		uintptr(unsafe.Pointer(className)), uintptr(unsafe.Pointer(title)), 0x00CF0000,
		defaultPosition, defaultPosition, 1100, 760, 0, 0, instance, 0)
	if w.hwnd == 0 {
		return fmt.Errorf("Could not create the MyPhoneLink window: %w", err)
	}
	return nil
}

func (w *desktopWindow) run() error {
	getMessage := user32.NewProc("GetMessageW")
	translate := user32.NewProc("TranslateMessage")
	dispatch := user32.NewProc("DispatchMessageW")
	var msg windowMessage
	for {
		result, _, err := getMessage.Call(uintptr(unsafe.Pointer(&msg)), 0, 0, 0)
		switch int32(result) {
		case -1:
			return fmt.Errorf("Could not read the MyPhoneLink window message: %w", err)
		case 0:
			return w.err
		}
		translate.Call(uintptr(unsafe.Pointer(&msg)))
		dispatch.Call(uintptr(unsafe.Pointer(&msg)))
	}
}

func (w *desktopWindow) handleMessage(hwnd, msg, wp, lp uintptr) uintptr {
	switch msg {
	case wmSize:
		if w.controller != nil && !w.closing && wp != 1 { // Ignore minimized bounds.
			_ = w.resize()
		}
		return 0
	case wmMove:
		if w.controller != nil && !w.closing {
			w.controller.call(controllerNotifyParentMoved)
		}
		return 0
	case wmStartupTimeout:
		if w.controller == nil && !w.closing {
			w.fail(errors.New("The MyPhoneLink window took too long to start. Restart the app and check that WebView2 is up to date"))
		}
		return 0
	case wmDestroy:
		w.closing = true
		if w.controller != nil {
			w.controller.call(controllerClose)
			w.controller.call(comRelease)
			w.controller = nil
		}
		user32.NewProc("PostQuitMessage").Call(0)
		return 0
	default:
		result, _, _ := user32.NewProc("DefWindowProcW").Call(hwnd, msg, wp, lp)
		return result
	}
}

func (w *desktopWindow) fail(err error) {
	w.err = err
	postMessage.Call(w.hwnd, wmClose, 0, 0)
}

func (w *desktopWindow) resize() error {
	var bounds windowRect
	if ok, _, err := getClientRect.Call(w.hwnd, uintptr(unsafe.Pointer(&bounds))); ok == 0 {
		return err
	}
	// AMD64 passes RECT indirectly, whereas Windows ARM64 uses two registers.
	var hr uintptr
	if runtime.GOARCH == "arm64" {
		words := *(*[2]uintptr)(unsafe.Pointer(&bounds))
		hr = w.controller.call(controllerSetBounds, words[0], words[1])
	} else {
		hr = w.controller.call(controllerSetBounds, uintptr(unsafe.Pointer(&bounds)))
	}
	if int32(hr) < 0 {
		return syscall.Errno(hr)
	}
	return nil
}

type controllerCompletion interface {
	created(uintptr, *comObject) uintptr
}
type navigationStarting interface {
	navigating(*comObject) uintptr
}
type newWindowRequested interface {
	popup(*comObject) uintptr
}

func init() {
	combridge.RegisterVTable[combridge.IUnknown, controllerCompletion]("{6C4819F3-C9B7-4260-8127-C9F5BDE7F68C}",
		func(this, hr uintptr, controller *comObject) uintptr {
			return combridge.Resolve[controllerCompletion](this).created(hr, controller)
		})
	combridge.RegisterVTable[combridge.IUnknown, navigationStarting]("{9ADBE429-F36D-432B-9DDC-F8881FBD76E3}",
		func(this, _ uintptr, args *comObject) uintptr {
			return combridge.Resolve[navigationStarting](this).navigating(args)
		})
	combridge.RegisterVTable[combridge.IUnknown, newWindowRequested]("{D4C185FE-C81C-4989-97AF-2D3FA7AB5651}",
		func(this, _ uintptr, args *comObject) uintptr {
			return combridge.Resolve[newWindowRequested](this).popup(args)
		})
}

func (w *desktopWindow) EnvironmentCompleted(result webviewloader.HRESULT, environment *webviewloader.ICoreWebView2Environment) webviewloader.HRESULT {
	if w.closing {
		return 0
	}
	if result < 0 || environment == nil {
		w.fail(fmt.Errorf("Could not initialize WebView2 (0x%08x)", uint32(result)))
		return 0
	}
	env := (*comObject)(unsafe.Pointer(environment))
	handler := combridge.New[controllerCompletion](w)
	defer handler.Close()
	// HWND is passed by value.
	hr := env.call(environmentCreateController, w.hwnd, handler.Ref())
	if int32(hr) < 0 {
		w.fail(fmt.Errorf("Could not create the WebView2 controller: %w", syscall.Errno(hr)))
	}
	return 0
}

func (w *desktopWindow) created(result uintptr, controller *comObject) uintptr {
	if w.closing {
		return 0
	}
	if int32(result) < 0 || controller == nil {
		w.fail(fmt.Errorf("Could not create the MyPhoneLink window (0x%08x)", uint32(result)))
		return 0
	}
	controller.call(comAddRef)
	w.controller = controller
	if err := w.configure(); err != nil {
		w.fail(fmt.Errorf("Could not display MyPhoneLink: %w", err))
	}
	return 0
}

func (w *desktopWindow) configure() error {
	var view *comObject
	hr := w.controller.call(controllerGetWebView, uintptr(unsafe.Pointer(&view)))
	if int32(hr) < 0 {
		return syscall.Errno(hr)
	}
	if view == nil {
		return errors.New("WebView2 returned an empty view")
	}
	defer view.call(comRelease)

	navigation, popup := combridge.New[navigationStarting](w), combridge.New[newWindowRequested](w)
	defer navigation.Close()
	defer popup.Close()
	var navToken, popupToken int64
	hr = view.call(viewAddNavigationStarting, navigation.Ref(), uintptr(unsafe.Pointer(&navToken)))
	if int32(hr) < 0 {
		return syscall.Errno(hr)
	}
	hr = view.call(viewAddNewWindowRequested, popup.Ref(), uintptr(unsafe.Pointer(&popupToken)))
	if int32(hr) < 0 {
		return syscall.Errno(hr)
	}

	var settings *comObject
	hr = view.call(viewGetSettings, uintptr(unsafe.Pointer(&settings)))
	if int32(hr) < 0 {
		return syscall.Errno(hr)
	}
	if settings == nil {
		return errors.New("WebView2 returned empty settings")
	}
	defer settings.call(comRelease)
	// The desktop UI uses ordinary HTTP and no native JS bindings.
	settings.call(settingsSetDevTools, 0)
	settings.call(settingsSetHostObjects, 0)
	settings.call(settingsSetWebMessages, 0)

	if err := w.resize(); err != nil {
		return err
	}
	address, err := windows.UTF16PtrFromString(w.address)
	if err != nil {
		return err
	}
	hr = view.call(viewNavigate, uintptr(unsafe.Pointer(address)))
	if int32(hr) < 0 {
		return syscall.Errno(hr)
	}
	hr = w.controller.call(controllerSetVisible, 1)
	if int32(hr) < 0 {
		return syscall.Errno(hr)
	}
	user32.NewProc("ShowWindow").Call(w.hwnd, 5)
	return nil
}

func (w *desktopWindow) navigating(args *comObject) uintptr {
	var uri *uint16
	hr := args.call(navigationGetURI, uintptr(unsafe.Pointer(&uri)))
	if int32(hr) >= 0 && uri != nil {
		defer ole32.NewProc("CoTaskMemFree").Call(uintptr(unsafe.Pointer(uri)))
		if target, err := url.Parse(windows.UTF16PtrToString(uri)); err == nil &&
			target.Scheme == w.origin.Scheme && target.Host == w.origin.Host && target.User == nil {
			return 0
		}
	}
	return args.call(navigationSetCancel, 1)
}

func (w *desktopWindow) popup(args *comObject) uintptr {
	return args.call(popupSetHandled, 1)
}
