package main

import (
	"errors"
	"log"
	"os"
	"syscall"
	"unsafe"
)

var (
	shell32  = syscall.NewLazyDLL("shell32.dll")
	ole32    = syscall.NewLazyDLL("ole32.dll")
	user32   = syscall.NewLazyDLL("user32.dll")
	kernel32 = syscall.NewLazyDLL("kernel32.dll")
)

type guid struct {
	Data1        uint32
	Data2, Data3 uint16
	Data4        [8]byte
}

func configDir() (string, error) {
	if local := os.Getenv("LOCALAPPDATA"); local != "" {
		return local, nil
	}
	return os.UserConfigDir()
}

func knownFolder(pictures bool) (string, error) {
	id := guid{0x374DE290, 0x123F, 0x4565, [8]byte{0x91, 0x64, 0x39, 0xC4, 0x92, 0x5E, 0x46, 0x7B}}
	if pictures {
		id = guid{0x33E28130, 0x4E1E, 0x4676, [8]byte{0x83, 0x5A, 0x98, 0x39, 0x5C, 0x3B, 0xC3, 0xBB}}
	}
	var ptr *uint16
	hr, _, _ := shell32.NewProc("SHGetKnownFolderPath").Call(uintptr(unsafe.Pointer(&id)), 0x4000, 0, uintptr(unsafe.Pointer(&ptr)))
	if hr != 0 || ptr == nil {
		return "", errors.New("Windows could not locate the requested user folder")
	}
	defer ole32.NewProc("CoTaskMemFree").Call(uintptr(unsafe.Pointer(ptr)))
	path := make([]uint16, 0, 260)
	for i := 0; i < 32768; i++ {
		c := *(*uint16)(unsafe.Add(unsafe.Pointer(ptr), i*2))
		if c == 0 {
			break
		}
		path = append(path, c)
	}
	return syscall.UTF16ToString(path), nil
}

func commitFile(tmp, dest string) error {
	src, e := syscall.UTF16PtrFromString(tmp)
	if e != nil {
		return e
	}
	dst, e := syscall.UTF16PtrFromString(dest)
	if e != nil {
		return e
	}
	ok, _, callErr := kernel32.NewProc("MoveFileExW").Call(uintptr(unsafe.Pointer(src)), uintptr(unsafe.Pointer(dst)), 0)
	if ok != 0 {
		return nil
	}
	if callErr == syscall.Errno(80) || callErr == syscall.Errno(183) {
		return os.ErrExist
	}
	return callErr
}

func fatal(err error) {
	msg, _ := syscall.UTF16PtrFromString(err.Error())
	caption, _ := syscall.UTF16PtrFromString("MyPhoneLink")
	user32.NewProc("MessageBoxW").Call(0, uintptr(unsafe.Pointer(msg)), uintptr(unsafe.Pointer(caption)), 0x10)
	log.Fatal(err)
}
