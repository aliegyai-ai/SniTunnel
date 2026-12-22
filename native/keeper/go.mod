module snitunnel/keeper

go 1.24

require snitunnel/witness v0.0.0

// «المحقّق» (native/witness، problems.md #100) جوه نفس البرنامج — ملف Go واحد في التطبيق بدل اتنين
replace snitunnel/witness => ../witness
