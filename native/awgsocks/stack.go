package main

import (
	"reflect"
	"unsafe"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
)

// noRACK بيقفل طريقة RACK في كشف الحزم الضايعة: في نسخة gVisor اللي المكتبة مثبّتاها، لو آخر كام حزمة في رفعة ضاعوا
// مع بعض، TCP بيبعت آخر واحدة تاني وبس، والرفعة بتقف للأبد من غير أي إعادة إرسال (problems.md #102). من غيرها بيرجع
// للطريقة القديمة (SACK + مؤقّت). المكتبة مابتدّيش باب للـ stack، فبناخده بالاسم — TestLostTail بيقع لو الاسم اتغيّر.
func noRACK(n *netstack.Net) bool {
	f := reflect.ValueOf(n).Elem().FieldByName("stack")
	if !f.IsValid() || f.Type() != reflect.TypeFor[*stack.Stack]() {
		return false
	}
	opt := tcpip.TCPRecovery(0)
	return (*(**stack.Stack)(unsafe.Pointer(f.UnsafeAddr()))).SetTransportProtocolOption(tcp.ProtocolNumber, &opt) == nil
}
