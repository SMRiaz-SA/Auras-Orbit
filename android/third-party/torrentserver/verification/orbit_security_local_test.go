package web

import (
	"github.com/gin-gonic/gin"
	"net"
	"net/http"
	"strings"
	"testing"
)

func TestOrbitLocalSecurityFixture(t *testing.T) {
	token := strings.Repeat("a", 64)
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	if !listener.Addr().(*net.TCPAddr).IP.Equal(net.IPv4(127, 0, 0, 1)) {
		t.Fatal("not loopback")
	}
	gin.SetMode(gin.ReleaseMode)
	r := gin.New()
	r.Use(requireOrbitAuth(token))
	r.GET("/echo", echo)
	srv := &http.Server{Handler: r}
	go srv.Serve(listener)
	defer srv.Close()
	if err := awaitHTTPServer(listener, token, make(chan error)); err != nil {
		t.Fatal(err)
	}
	client := &http.Client{Transport: &http.Transport{Proxy: nil}}
	defer client.CloseIdleConnections()
	for _, tc := range []struct {
		token  string
		status int
	}{{token, 200}, {"", 401}, {"bad", 401}} {
		req, _ := http.NewRequest("GET", "http://"+listener.Addr().String()+"/echo", nil)
		req.Header.Set("Origin", "https://untrusted.example")
		req.Header.Set("X-Orbit-Torrent-Token", tc.token)
		resp, err := client.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != tc.status || resp.Header.Get("Access-Control-Allow-Origin") != "" {
			t.Fatalf("status=%d cors=%s", resp.StatusCode, resp.Header.Get("Access-Control-Allow-Origin"))
		}
	}
}
