package config

import "testing"

func TestValidateRequiresStrongRuntimeSecrets(t *testing.T) {
	base := &Config{DeviceSecret: "device-secret-that-is-long-enough-1234", JWTSecret: "jwt-secret-that-is-long-enough-1234", DefaultAdmin: "admin"}
	if err := base.Validate(); err != nil {
		t.Fatalf("valid configuration rejected: %v", err)
	}

	for name, cfg := range map[string]*Config{
		"missing device secret": {JWTSecret: base.JWTSecret, DefaultAdmin: "admin"},
	} {
		t.Run(name, func(t *testing.T) {
			if err := cfg.Validate(); err == nil {
				t.Fatal("expected configuration validation error")
			}
		})
	}
}
