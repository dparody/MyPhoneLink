package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"embed"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"flag"
	"fmt"
	"io"
	"io/fs"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	qrcode "github.com/skip2/go-qrcode"
)

//go:embed ui/*
var web embed.FS

const transferLimit int64 = 32 << 30

type phone struct {
	ID    string    `json:"id"`
	Name  string    `json:"name"`
	Token string    `json:"token"`
	Last  time.Time `json:"-"`
	Queue chan *job `json:"-"`
}

type job struct {
	ID        string             `json:"id"`
	Action    string             `json:"action"`
	Args      map[string]string  `json:"args"`
	PhoneID   string             `json:"-"`
	Upload    string             `json:"-"`
	Context   context.Context    `json:"-"`
	Done      chan result        `json:"-"`
	Delivered bool               `json:"-"`
	Receiving bool               `json:"-"`
	Staged    string             `json:"-"`
	Cancel    context.CancelFunc `json:"-"`
}

type result struct {
	path string
	err  error
}

type server struct {
	mu                                        sync.Mutex
	phones                                    map[string]*phone
	jobs                                      map[string]*job
	root, staging, pin, uiHost, secret, label string
	pairCode                                  string
	pairUntil                                 time.Time
	port                                      int
}

func randomToken() string {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(b)
}

func newServer(root string) (*server, error) {
	staging, err := os.MkdirTemp(root, "session-")
	if err != nil {
		return nil, err
	}
	name, _ := os.Hostname()
	s := &server{phones: map[string]*phone{}, jobs: map[string]*job{}, root: root, staging: staging, secret: randomToken(), label: name}
	stored, err := os.ReadFile(filepath.Join(root, "phones.json"))
	if err == nil {
		if err = json.Unmarshal(stored, &s.phones); err != nil || s.phones == nil {
			if err == nil {
				err = errors.New("invalid saved phones")
			}
			_ = os.RemoveAll(staging)
			return nil, err
		}
		for _, p := range s.phones {
			p.Queue = make(chan *job, 32)
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		_ = os.RemoveAll(staging)
		return nil, err
	}
	return s, nil
}

func (s *server) savePhones() error {
	data, err := json.MarshalIndent(s.phones, "", "  ")
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(s.root, "phones-")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	_, writeErr := f.Write(data)
	if err = errors.Join(writeErr, f.Close()); err != nil {
		return err
	}
	return os.Rename(f.Name(), filepath.Join(s.root, "phones.json"))
}

func certificate(root string) (tls.Certificate, error) {
	path := filepath.Join(root, "identity.pem")
	buf, err := os.ReadFile(path)
	if err == nil {
		return tls.X509KeyPair(buf, buf)
	}
	if !errors.Is(err, os.ErrNotExist) {
		return tls.Certificate{}, err
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return tls.Certificate{}, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		return tls.Certificate{}, err
	}
	template := &x509.Certificate{
		SerialNumber: serial, Subject: pkix.Name{CommonName: "MyPhoneLink"},
		NotBefore: time.Now().Add(-24 * time.Hour), NotAfter: time.Now().AddDate(10, 0, 0),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		return tls.Certificate{}, err
	}
	private, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return tls.Certificate{}, err
	}
	buf = append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: private})...)
	if err = os.WriteFile(path, buf, 0600); err != nil {
		return tls.Certificate{}, err
	}
	return tls.X509KeyPair(buf, buf)
}

func jsonOut(w http.ResponseWriter, data any) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(data)
}

func problem(w http.ResponseWriter, status int, err string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": err})
}

func decode(w http.ResponseWriter, r *http.Request, out any) error {
	d := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10))
	d.DisallowUnknownFields()
	return d.Decode(out)
}

func limitedCopy(w http.ResponseWriter, r *http.Request, dst io.Writer) error {
	if r.ContentLength > transferLimit {
		return errors.New("Files must be 32 GiB or smaller")
	}
	_, err := io.Copy(dst, http.MaxBytesReader(w, r.Body, transferLimit))
	return err
}

func validID(value string) bool {
	if len(value) == 0 || len(value) > 80 {
		return false
	}
	for _, c := range value {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_') {
			return false
		}
	}
	return true
}

func equal(a, b string) bool { return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1 }

func (s *server) phoneAPI() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /pair", func(w http.ResponseWriter, r *http.Request) {
		var req struct{ ID, Name, Code string }
		if decode(w, r, &req) != nil || !validID(req.ID) || strings.TrimSpace(req.Name) == "" || len(req.Name) > 200 {
			problem(w, 400, "Invalid phone information")
			return
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.pairCode == "" || time.Now().After(s.pairUntil) || !equal(req.Code, s.pairCode) {
			problem(w, 403, "Pairing code expired or already used")
			return
		}
		old := s.phones[req.ID]
		p := &phone{ID: req.ID, Name: strings.TrimSpace(req.Name), Token: randomToken(), Queue: make(chan *job, 32)}
		s.phones[p.ID] = p
		if err := s.savePhones(); err != nil {
			if old != nil {
				s.phones[p.ID] = old
			} else {
				delete(s.phones, p.ID)
			}
			problem(w, 500, "Could not save the phone")
			return
		}
		if old != nil {
			s.cancelJobs(old.ID)
		}
		s.pairCode = ""
		jsonOut(w, map[string]string{"token": p.Token})
	})
	m.HandleFunc("GET /poll", func(w http.ResponseWriter, r *http.Request) {
		p := s.authorize(w, r)
		if p == nil {
			return
		}
		timer := time.NewTimer(18 * time.Second)
		defer timer.Stop()
		for {
			select {
			case j := <-p.Queue:
				s.mu.Lock()
				valid := s.phones[p.ID] == p && s.jobs[j.ID] == j && j.Context.Err() == nil
				if valid {
					j.Delivered = true
				}
				s.mu.Unlock()
				if valid {
					jsonOut(w, j)
					return
				}
			case <-timer.C:
				w.WriteHeader(http.StatusNoContent)
				return
			case <-r.Context().Done():
				return
			}
		}
	})
	m.HandleFunc("GET /job/{id}/upload", func(w http.ResponseWriter, r *http.Request) {
		j := s.phoneJob(w, r)
		if j == nil {
			return
		}
		if j.Upload == "" {
			http.NotFound(w, r)
			return
		}
		http.ServeFile(w, r, j.Upload)
	})
	m.HandleFunc("POST /job/{id}/result", func(w http.ResponseWriter, r *http.Request) {
		j := s.phoneJob(w, r)
		if j == nil {
			return
		}
		s.mu.Lock()
		if j.Receiving || j.Staged != "" || s.jobs[j.ID] != j {
			s.mu.Unlock()
			problem(w, 409, "A response is already staged")
			return
		}
		j.Receiving = true
		s.mu.Unlock()
		defer func() { s.mu.Lock(); j.Receiving = false; s.mu.Unlock() }()
		f, err := os.CreateTemp(s.staging, "result-")
		if err != nil {
			problem(w, 500, err.Error())
			return
		}
		path := f.Name()
		defer func() {
			if path != "" {
				_ = os.Remove(path)
			}
		}()
		if err = errors.Join(limitedCopy(w, r, f), f.Close()); err != nil {
			problem(w, 400, "Receiving data from Android failed")
			return
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.jobs[j.ID] != j || j.Context.Err() != nil {
			problem(w, 410, "Transfer expired")
			return
		}
		j.Staged = path
		path = ""
		w.WriteHeader(http.StatusNoContent)
	})
	m.HandleFunc("POST /job/{id}/commit", func(w http.ResponseWriter, r *http.Request) {
		j := s.phoneJob(w, r)
		if j == nil {
			return
		}
		var res result
		if r.URL.Query().Get("error") == "1" {
			msg, _ := io.ReadAll(io.LimitReader(r.Body, 4096))
			res.err = errors.New(string(msg))
		}
		s.mu.Lock()
		if s.jobs[j.ID] != j || (res.err == nil && j.Staged == "") {
			s.mu.Unlock()
			problem(w, 409, "No response is staged")
			return
		}
		res.path = j.Staged
		j.Staged = ""
		s.mu.Unlock()
		select {
		case j.Done <- res:
			w.WriteHeader(204)
		case <-j.Context.Done():
			if res.path != "" {
				_ = os.Remove(res.path)
			}
			problem(w, 410, "Transfer expired")
		case <-r.Context().Done():
			if res.path != "" {
				_ = os.Remove(res.path)
			}
		}
	})
	return m
}

func (s *server) authorize(w http.ResponseWriter, r *http.Request) *phone {
	s.mu.Lock()
	defer s.mu.Unlock()
	p := s.phones[r.Header.Get("X-Phone-ID")]
	if p == nil || !equal(r.Header.Get("Authorization"), "Bearer "+p.Token) {
		problem(w, 401, "This PC needs to be paired again")
		return nil
	}
	p.Last = time.Now()
	return p
}

func (s *server) phoneJob(w http.ResponseWriter, r *http.Request) *job {
	p := s.authorize(w, r)
	if p == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	j := s.jobs[r.PathValue("id")]
	if j == nil || j.PhoneID != p.ID || !j.Delivered || s.phones[p.ID] != p {
		problem(w, 404, "Transfer is unavailable")
		return nil
	}
	return j
}

// cancelJobs runs with the server mutex held.
func (s *server) cancelJobs(id string) {
	for _, j := range s.jobs {
		if j.PhoneID == id {
			j.Cancel()
		}
	}
}

func (s *server) online(p *phone) bool {
	if time.Since(p.Last) < 42*time.Second {
		return true
	}
	for _, j := range s.jobs {
		if j.PhoneID == p.ID && j.Delivered && j.Context.Err() == nil {
			return true
		}
	}
	return false
}

func (s *server) execute(parent context.Context, id, action, upload string, args map[string]string, timeout time.Duration) (string, error) {
	ctx, cancel := context.WithTimeout(parent, timeout)
	defer cancel()
	j := &job{ID: randomToken(), Action: action, Args: args, PhoneID: id, Upload: upload, Context: ctx, Cancel: cancel, Done: make(chan result)}
	s.mu.Lock()
	p := s.phones[id]
	if p == nil || !s.online(p) {
		s.mu.Unlock()
		return "", errors.New("Open MyPhoneLink on this phone and wait for it to connect")
	}
	s.jobs[j.ID] = j
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		delete(s.jobs, j.ID)
		if j.Staged != "" {
			_ = os.Remove(j.Staged)
		}
		s.mu.Unlock()
	}()
	select {
	case p.Queue <- j:
	case <-ctx.Done():
		return "", ctx.Err()
	}
	select {
	case res := <-j.Done:
		if res.err != nil {
			if res.path != "" {
				_ = os.Remove(res.path)
			}
			return "", res.err
		}
		return res.path, nil
	case <-ctx.Done():
		return "", errors.New("The phone did not respond in time")
	}
}

func lanAddresses() ([]string, map[string]string) {
	addresses := []string{}
	names := map[string]string{}
	ifaces, _ := net.Interfaces()
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, a := range addrs {
			ip, _, err := net.ParseCIDR(a.String())
			if err != nil || ip.To4() == nil || !ip.IsPrivate() {
				continue
			}
			address := ip.String()
			if _, exists := names[address]; !exists {
				addresses = append(addresses, address)
				names[address] = iface.Name
			}
		}
	}
	// Prefer interfaces whose names identify them as Wi-Fi.
	wifi := func(address string) bool {
		name := strings.ToLower(names[address])
		return strings.Contains(name, "wi-fi") || strings.Contains(name, "wifi") ||
			strings.Contains(name, "wireless") || strings.HasPrefix(name, "wl")
	}
	slices.SortStableFunc(addresses, func(a, b string) int {
		switch {
		case wifi(a) && !wifi(b):
			return -1
		case !wifi(a) && wifi(b):
			return 1
		default:
			return 0
		}
	})
	return addresses, names
}

func (s *server) desktopAPI(shutdown func()) http.Handler {
	m := http.NewServeMux()
	assets, _ := fs.Sub(web, "ui")
	m.Handle("GET /", http.FileServer(http.FS(assets)))
	m.HandleFunc("GET /api/state", func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		items := []map[string]any{}
		for _, p := range s.phones {
			items = append(items, map[string]any{"id": p.ID, "name": p.Name, "online": s.online(p)})
		}
		addresses, adapters := lanAddresses()
		jsonOut(w, map[string]any{"name": s.label, "phones": items, "addresses": addresses, "adapters": adapters, "port": s.port})
	})
	m.HandleFunc("POST /api/pair", func(w http.ResponseWriter, r *http.Request) {
		var req struct{ Host string }
		if decode(w, r, &req) != nil {
			problem(w, 400, "Invalid Wi-Fi address")
			return
		}
		_, adapters := lanAddresses()
		if _, found := adapters[req.Host]; !found {
			problem(w, 400, "Choose an active private IPv4 address")
			return
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		s.pairCode = randomToken()
		s.pairUntil = time.Now().Add(5 * time.Minute)
		data, _ := json.Marshal(map[string]string{"host": net.JoinHostPort(req.Host, strconv.Itoa(s.port)), "name": s.label, "pin": s.pin, "code": s.pairCode})
		value := "PL1." + base64.RawURLEncoding.EncodeToString(data)
		png, err := qrcode.Encode(value, qrcode.Medium, 380)
		if err != nil {
			problem(w, 500, "Could not create pairing QR code")
			return
		}
		jsonOut(w, map[string]string{"value": value, "qr": "data:image/png;base64," + base64.StdEncoding.EncodeToString(png)})
	})
	m.HandleFunc("DELETE /api/phone/{id}", func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		id := r.PathValue("id")
		p := s.phones[id]
		delete(s.phones, id)
		if err := s.savePhones(); err != nil {
			if p != nil {
				s.phones[id] = p
			}
			problem(w, 500, "Could not remove the phone")
			return
		}
		s.cancelJobs(id)
		w.WriteHeader(204)
	})
	m.HandleFunc("POST /api/phone/{id}/action", s.desktopAction)
	m.HandleFunc("PUT /api/phone/{id}/upload", s.desktopUpload)
	m.HandleFunc("POST /api/quit", func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204); go shutdown() })
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Host != s.uiHost {
			http.Error(w, "Invalid host", 421)
			return
		}
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Content-Security-Policy", "default-src 'self'; img-src 'self' blob: data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
		w.Header().Set("Referrer-Policy", "no-referrer")
		if strings.HasPrefix(r.URL.Path, "/api/") && !equal(r.Header.Get("X-MyPhoneLink-Session"), s.secret) {
			problem(w, 403, "Open the desktop app to start a session")
			return
		}
		m.ServeHTTP(w, r)
	})
}

func (s *server) desktopAction(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Action string
		Args   map[string]string
	}
	if decode(w, r, &req) != nil {
		problem(w, 400, "Invalid request")
		return
	}
	timeout := 60 * time.Second
	switch req.Action {
	case "status", "gallery", "contacts", "contact-save", "sms", "sms-send", "calls", "apps", "files", "folders", "file-browse", "file-rename", "file-delete", "thumb", "call":
	case "delete", "gallery-delete":
		timeout = 5 * time.Minute
	case "download":
		timeout = 2 * time.Hour
	default:
		problem(w, 400, "Unknown operation")
		return
	}
	path, err := s.execute(r.Context(), r.PathValue("id"), req.Action, "", req.Args, timeout)
	if err != nil {
		problem(w, 409, err.Error())
		return
	}
	defer os.Remove(path)
	if req.Action == "download" {
		kind := req.Args["kind"]
		mime := req.Args["mime"]
		pictures := kind == "media" || (kind == "file" || kind == "storage") && (strings.HasPrefix(mime, "image/") || strings.HasPrefix(mime, "video/"))
		folder, err := knownFolder(pictures)
		if err == nil {
			var dest string
			dest, err = saveDownload(path, folder, req.Args["name"])
			if err == nil {
				jsonOut(w, map[string]string{"saved": dest})
				return
			}
		}
		problem(w, 500, err.Error())
		return
	}
	if req.Action == "thumb" {
		w.Header().Set("Content-Type", "image/jpeg")
	} else {
		w.Header().Set("Content-Type", "application/json")
	}
	f, err := os.Open(path)
	if err != nil {
		problem(w, 500, "Could not read the phone response")
		return
	}
	defer f.Close()
	_, _ = io.Copy(w, f)
}

func (s *server) desktopUpload(w http.ResponseWriter, r *http.Request) {
	query := r.URL.Query()
	name := safeName(query.Get("name"))
	if name == "" {
		problem(w, 400, "The file needs a valid name")
		return
	}
	f, err := os.CreateTemp(s.staging, "upload-")
	if err != nil {
		problem(w, 500, err.Error())
		return
	}
	defer os.Remove(f.Name())
	if err = errors.Join(limitedCopy(w, r, f), f.Close()); err != nil {
		problem(w, 400, err.Error())
		return
	}
	args := map[string]string{"name": name, "mime": query.Get("mime"), "folder": query.Get("folder"), "install": query.Get("install")}
	path, err := s.execute(r.Context(), r.PathValue("id"), "upload", f.Name(), args, 2*time.Hour)
	if err != nil {
		problem(w, 409, err.Error())
		return
	}
	defer os.Remove(path)
	w.Header().Set("Content-Type", "application/json")
	data, err := os.ReadFile(path)
	if err != nil {
		problem(w, 500, "Could not read the transfer receipt")
		return
	}
	_, _ = w.Write(data)
}

func safeName(name string) string {
	name = filepath.Base(strings.ReplaceAll(name, "\\", "/"))
	name = strings.Map(func(c rune) rune {
		if c < 32 || strings.ContainsRune(`<>:"/\|?*`, c) {
			return '_'
		}
		return c
	}, name)
	name = strings.Trim(name, " .")
	if name == "" {
		return ""
	}
	first, _, _ := strings.Cut(strings.ToUpper(name), ".")
	switch first {
	case "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "COM¹", "COM²", "COM³", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9", "LPT¹", "LPT²", "LPT³":
		name = "_" + name
	}
	return name
}

func saveDownload(source, folder, name string) (string, error) {
	name = safeName(name)
	if name == "" {
		return "", errors.New("The file needs a valid name")
	}
	if err := os.MkdirAll(folder, 0755); err != nil {
		return "", err
	}
	in, err := os.Open(source)
	if err != nil {
		return "", err
	}
	defer in.Close()
	tmp, err := os.CreateTemp(folder, ".relay-")
	if err != nil {
		return "", err
	}
	defer os.Remove(tmp.Name())
	if err = errors.Join(copyFile(tmp, in), tmp.Close()); err != nil {
		return "", err
	}
	extension := filepath.Ext(name)
	stem := strings.TrimSuffix(name, extension)
	for i := 0; i < 10000; i++ {
		candidate := name
		if i > 0 {
			candidate = fmt.Sprintf("%s (%d)%s", stem, i, extension)
		}
		dest := filepath.Join(folder, candidate)
		err = commitFile(tmp.Name(), dest)
		if errors.Is(err, os.ErrExist) {
			continue
		}
		if err != nil {
			return "", err
		}
		return dest, nil
	}
	return "", errors.New("No available name in the destination folder")
}

func copyFile(out *os.File, in *os.File) error {
	if _, err := io.Copy(out, in); err != nil {
		return err
	}
	return out.Sync()
}

func main() {
	uiPort := flag.Int("ui-port", 0, "local user interface port")
	lanPort := flag.Int("lan-port", 47821, "Wi-Fi pairing port")
	noBrowser := flag.Bool("no-browser", false, "print the local UI URL")
	stateDir := flag.String("state-dir", "", "override the application data directory")
	flag.Parse()
	if *stateDir == "" {
		dir, err := configDir()
		if err != nil {
			fatal(err)
		}
		*stateDir = filepath.Join(dir, "MyPhoneLink")
		// Existing installations keep their paired phones and PC identity.
		legacy := filepath.Join(dir, "Relay Phone Link")
		if _, err := os.Stat(*stateDir); errors.Is(err, os.ErrNotExist) {
			if _, err := os.Stat(filepath.Join(legacy, "identity.pem")); err == nil {
				*stateDir = legacy
			}
		}
	}
	if err := os.MkdirAll(*stateDir, 0700); err != nil {
		fatal(err)
	}
	lan, err := net.Listen("tcp4", fmt.Sprintf("0.0.0.0:%d", *lanPort))
	if err != nil {
		fatal(fmt.Errorf("Could not open the Wi-Fi port. Check if MyPhoneLink is already running. %w", err))
	}
	defer lan.Close()
	s, err := newServer(*stateDir)
	if err != nil {
		fatal(err)
	}
	defer os.RemoveAll(s.staging)
	cert, err := certificate(s.root)
	if err != nil {
		fatal(err)
	}
	hash := sha256.Sum256(cert.Certificate[0])
	s.pin = hex.EncodeToString(hash[:])
	s.port = lan.Addr().(*net.TCPAddr).Port
	local, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", *uiPort))
	if err != nil {
		fatal(err)
	}
	defer local.Close()
	s.uiHost = local.Addr().String()
	quit := make(chan struct{})
	var once sync.Once
	shutdown := func() { once.Do(func() { close(quit) }) }
	ui := &http.Server{Handler: s.desktopAPI(shutdown), ReadHeaderTimeout: 8 * time.Second, IdleTimeout: 45 * time.Second}
	link := &http.Server{Handler: s.phoneAPI(), ReadHeaderTimeout: 8 * time.Second, IdleTimeout: 50 * time.Second, TLSConfig: &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{cert}}}
	go func() {
		if err := link.ServeTLS(lan, "", ""); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Print(err)
			shutdown()
		}
	}()
	go func() {
		if err := ui.Serve(local); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Print(err)
			shutdown()
		}
	}()
	address := "http://" + s.uiHost + "/#" + url.PathEscape(s.secret)
	var desktopErr error
	if *noBrowser {
		fmt.Println(address)
	} else {
		desktopErr = openDesktop(address, *stateDir, quit, shutdown)
		if desktopErr != nil {
			shutdown()
		}
	}
	<-quit
	_ = link.Close()
	_ = ui.Close()
	if desktopErr != nil {
		_ = os.RemoveAll(s.staging)
		fatal(desktopErr)
	}
}
