//go:build !windows

package main

import (
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
)

func configDir() (string, error) { return os.UserConfigDir() }

func knownFolder(pictures bool) (string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	folder := "Downloads"
	if pictures {
		folder = "Pictures"
	}
	return filepath.Join(home, folder), nil
}

func commitFile(src, dest string) error { return os.Link(src, dest) }
func openDesktop(address, _ string, _ <-chan struct{}, _ func()) error {
	fmt.Println(address)
	return exec.Command("xdg-open", address).Start()
}
func fatal(err error) { log.Fatal(err) }
