module snitunnel/keeper

go 1.26.0

require (
	github.com/quic-go/quic-go v0.67.0
	snitunnel/witness v0.0.0
)

require (
	golang.org/x/crypto v0.60.0 // indirect
	golang.org/x/net v0.64.0 // indirect
	golang.org/x/sys v0.50.0 // indirect
)

// «المحقّق» (native/witness، problems.md #100) جوه نفس البرنامج — ملف Go واحد في التطبيق بدل اتنين
replace snitunnel/witness => ../witness
