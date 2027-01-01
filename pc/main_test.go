package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestPairedTransfers(t *testing.T) {
	s, err := newServer(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	lan := httptest.NewTLSServer(s.phoneAPI())
	defer lan.Close()
	response := func(method, route, id, token, body string, want int) []byte {
		t.Helper()
		req, err := http.NewRequest(method, lan.URL+route, strings.NewReader(body))
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set("X-Phone-ID", id)
		req.Header.Set("Authorization", "Bearer "+token)
		res, err := lan.Client().Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		data, err := io.ReadAll(res.Body)
		if err != nil || res.StatusCode != want {
			t.Fatalf("%s %s: status %d, want %d, error %v, body %s", method, route, res.StatusCode, want, err, data)
		}
		return data
	}
	pair := func(id string) string {
		t.Helper()
		key := randomToken()
		s.mu.Lock()
		s.pairCode, s.pairUntil = key, time.Now().Add(time.Minute)
		s.mu.Unlock()
		body, _ := json.Marshal(map[string]string{"id": id, "name": "Test phone", "code": key})
		var paired map[string]string
		if err := json.Unmarshal(response("POST", "/pair", "", "", string(body), 200), &paired); err != nil {
			t.Fatal(err)
		}
		response("POST", "/pair", "", "", string(body), 403)
		return paired["token"]
	}
	first, second := pair("phone-1"), pair("phone-2")
	response("GET", "/poll", "phone-1", second, "", 401)
	source := filepath.Join(t.TempDir(), "sample")
	data := "wireless file bytes"
	if err := os.WriteFile(source, []byte(data), 0600); err != nil {
		t.Fatal(err)
	}
	type outcome struct {
		path string
		err  error
	}
	start := func(name string) <-chan outcome {
		t.Helper()
		ready := make(chan outcome, 1)
		s.mu.Lock()
		s.phones["phone-1"].Last = time.Now()
		s.mu.Unlock()
		go func() {
			path, err := s.execute(context.Background(), "phone-1", name, source, map[string]string{"name": "photo.jpg"}, 5*time.Second)
			ready <- outcome{path, err}
		}()
		return ready
	}
	poll := func() string {
		t.Helper()
		var cmd job
		if err := json.Unmarshal(response("GET", "/poll", "phone-1", first, "", 200), &cmd); err != nil {
			t.Fatal(err)
		}
		return "/job/" + cmd.ID
	}
	done := start("upload")
	route := poll()
	response("GET", route+"/upload", "phone-2", second, "", 404)
	if string(response("GET", route+"/upload", "phone-1", first, "", 200)) != data {
		t.Fatal("Windows sent the wrong bytes")
	}
	response("POST", route+"/commit", "phone-1", first, "", 409)
	response("POST", route+"/result", "phone-1", first, data, 204)
	select {
	case <-done:
		t.Fatal("Staging alone completed the transfer")
	default:
	}
	response("POST", route+"/commit", "phone-1", first, "", 204)
	answer := <-done
	if answer.err != nil {
		t.Fatal(answer.err)
	}
	actual, err := os.ReadFile(answer.path)
	if err != nil || !bytes.Equal(actual, []byte(data)) {
		t.Fatalf("Unexpected bytes from Android: %s, %v", actual, err)
	}
	done = start("delete")
	route = poll()
	response("POST", route+"/result", "phone-1", first, "partial", 204)
	response("POST", route+"/commit?error=1", "phone-1", first, "Declined on Android", 204)
	answer = <-done
	if answer.err == nil || answer.err.Error() != "Declined on Android" || answer.path != "" {
		t.Fatalf("Android error should discard partial results: %+v", answer)
	}
}

func TestDesktopSessionAndCollision(t *testing.T) {
	s, err := newServer(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	s.uiHost = "127.0.0.1:3000"
	handle := s.desktopAPI(func() {})
	for _, test := range []struct {
		host, token string
		status      int
	}{
		{"localhost:3000", s.secret, 421},
		{s.uiHost, "", 403},
		{s.uiHost, s.secret, 200},
	} {
		r := httptest.NewRequest("GET", "http://"+test.host+"/api/state", nil)
		r.Header.Set("X-MyPhoneLink-Session", test.token)
		w := httptest.NewRecorder()
		handle.ServeHTTP(w, r)
		if w.Code != test.status {
			t.Errorf("got status %d, want %d", w.Code, test.status)
		}
	}
	dir := t.TempDir()
	input := filepath.Join(dir, "source")
	if err := os.WriteFile(input, []byte("test data"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"_CON.txt", "_CON (1).txt"} {
		got, err := saveDownload(input, dir, "..\\CON.txt")
		if err != nil || filepath.Base(got) != want {
			t.Fatalf("saveDownload returned %q, %v; want %s", got, err, want)
		}
	}
}
