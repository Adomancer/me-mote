// input-helper membuat mouse dan keyboard virtual lewat /dev/uinput.
// Perintah dibaca dari stdin, satu objek JSON per baris.
package main

import (
	"bufio"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"os"
	"syscall"
	"time"
	"unsafe"
)

const (
	uiDevCreate = 0x5501
	uiDevDestr  = 0x5502
	uiDevSetup  = 0x405c5503
	uiAbsSetup  = 0x401c5504
	uiSetEv     = 0x40045564
	uiSetKey    = 0x40045565
	uiSetRel    = 0x40045566
	uiSetAbs    = 0x40045567

	evSyn, evKey, evRel, evAbs = 0, 1, 2, 3

	relX, relY, relHWheel, relWheel = 0, 1, 6, 8
	relWheelHi, relHWheelHi         = 11, 12

	absMax     = 65535
	btnLeft    = 0x110
	btnRight   = 0x111
	btnMiddle  = 0x112
	keyShift   = 42
	maxKeyCode = 248
)

type device struct{ f *os.File }

func ioctl(f *os.File, req, arg uintptr) error {
	if _, _, e := syscall.Syscall(syscall.SYS_IOCTL, f.Fd(), req, arg); e != 0 {
		return e
	}
	return nil
}

func newDevice(name string, product uint16, bits map[uintptr][]int, abs bool) (*device, error) {
	f, err := os.OpenFile("/dev/uinput", os.O_WRONLY, 0)
	if err != nil {
		return nil, err
	}
	for req, codes := range bits {
		for _, c := range codes {
			if err := ioctl(f, req, uintptr(c)); err != nil {
				return nil, fmt.Errorf("%s: set bit %d: %w", name, c, err)
			}
		}
	}
	if abs {
		for _, code := range []uint16{0, 1} {
			var b [28]byte
			binary.NativeEndian.PutUint16(b[0:], code)
			binary.NativeEndian.PutUint32(b[12:], absMax)
			if err := ioctl(f, uiAbsSetup, uintptr(unsafe.Pointer(&b[0]))); err != nil {
				return nil, fmt.Errorf("%s: abs setup: %w", name, err)
			}
		}
	}
	var s [92]byte
	binary.NativeEndian.PutUint16(s[0:], 0x06) // BUS_VIRTUAL
	binary.NativeEndian.PutUint16(s[2:], 0x1209)
	binary.NativeEndian.PutUint16(s[4:], product)
	binary.NativeEndian.PutUint16(s[6:], 1)
	copy(s[8:87], name)
	if err := ioctl(f, uiDevSetup, uintptr(unsafe.Pointer(&s[0]))); err != nil {
		return nil, fmt.Errorf("%s: setup: %w", name, err)
	}
	if err := ioctl(f, uiDevCreate, 0); err != nil {
		return nil, fmt.Errorf("%s: create: %w", name, err)
	}
	return &device{f}, nil
}

type event struct {
	typ, code uint16
	val       int32
}

// emit mengirim semua event sebagai satu frame yang ditutup SYN_REPORT.
func (d *device) emit(evs ...event) {
	buf := make([]byte, 0, 24*(len(evs)+1))
	for _, e := range append(evs, event{evSyn, 0, 0}) {
		var b [24]byte // struct input_event 64-bit; waktu diisi kernel
		binary.NativeEndian.PutUint16(b[16:], e.typ)
		binary.NativeEndian.PutUint16(b[18:], e.code)
		binary.NativeEndian.PutUint32(b[20:], uint32(e.val))
		buf = append(buf, b[:]...)
	}
	if _, err := d.f.Write(buf); err != nil {
		fmt.Fprintln(os.Stderr, "write:", err)
	}
}

type command struct {
	T    string  `json:"t"`
	X    float64 `json:"x"`
	Y    float64 `json:"y"`
	B    string  `json:"b"`
	Code int     `json:"code"`
	Down bool    `json:"down"`
	S    string  `json:"s"`
}

type stroke struct {
	code  uint16
	shift bool
}

// Layout US, sama dengan konfigurasi Hyprland.
func buildKeymap() map[rune]stroke {
	m := map[rune]stroke{' ': {57, false}, '\n': {28, false}, '\t': {15, false}}
	row := func(plain, shifted string, start uint16) {
		s := []rune(shifted)
		for i, r := range []rune(plain) {
			m[r] = stroke{start + uint16(i), false}
			m[s[i]] = stroke{start + uint16(i), true}
		}
	}
	row("1234567890-=", "!@#$%^&*()_+", 2)
	row("qwertyuiop[]", "QWERTYUIOP{}", 16)
	row("asdfghjkl;'`", "ASDFGHJKL:\"~", 30)
	row("\\zxcvbnm,./", "|ZXCVBNM<>?", 43)
	return m
}

func clamp01(v float64) float64 { return min(1, max(0, v)) }

type wheel struct{ v, h float64 }

func main() {
	keys := make([]int, 0, maxKeyCode)
	for i := 1; i <= maxKeyCode; i++ {
		keys = append(keys, i)
	}
	buttons := []int{btnLeft, btnRight, btnMiddle}
	fail := func(err error) {
		if err != nil {
			fmt.Fprintln(os.Stderr, "input-helper:", err)
			os.Exit(1)
		}
	}
	tablet, err := newDevice("control-pointer-abs", 1, map[uintptr][]int{
		uiSetEv: {evKey, evAbs}, uiSetKey: buttons, uiSetAbs: {0, 1},
	}, true)
	fail(err)
	mouse, err := newDevice("control-pointer-rel", 2, map[uintptr][]int{
		uiSetEv: {evKey, evRel}, uiSetKey: buttons,
		uiSetRel: {relX, relY, relWheel, relHWheel, relWheelHi, relHWheelHi},
	}, false)
	fail(err)
	kbd, err := newDevice("control-keyboard", 3, map[uintptr][]int{
		uiSetEv: {evKey}, uiSetKey: keys,
	}, false)
	fail(err)
	devices := []*device{tablet, mouse, kbd}

	keymap := buildKeymap()
	held := map[uint16]*device{} // supaya tidak ada tombol yang nyangkut
	press := func(d *device, code uint16, down bool) {
		v := int32(0)
		if down {
			v = 1
			held[code] = d
		} else {
			delete(held, code)
		}
		d.emit(event{evKey, code, v})
	}
	releaseAll := func() {
		for c, d := range held {
			press(d, c, false)
		}
	}
	defer func() {
		releaseAll()
		for _, d := range devices {
			ioctl(d.f, uiDevDestr, 0)
		}
	}()

	time.Sleep(300 * time.Millisecond) // beri waktu compositor mengenali device
	fmt.Println("ready")

	var rest struct{ x, y float64 }
	var hi, notch wheel
	step := func(acc *float64, add, unit float64) int32 {
		*acc += add
		n := int32(*acc / unit)
		*acc -= float64(n) * unit
		return n
	}
	sc := bufio.NewScanner(os.Stdin)
	sc.Buffer(make([]byte, 64*1024), 1024*1024)
	for sc.Scan() {
		var c command
		if err := json.Unmarshal(sc.Bytes(), &c); err != nil {
			fmt.Fprintln(os.Stderr, "json:", err)
			continue
		}
		switch c.T {
		case "abs":
			tablet.emit(event{evAbs, 0, int32(clamp01(c.X) * absMax)}, event{evAbs, 1, int32(clamp01(c.Y) * absMax)})
		case "rel":
			mouse.emit(event{evRel, relX, step(&rest.x, c.X, 1)}, event{evRel, relY, step(&rest.y, c.Y, 1)})
		case "btn":
			code := map[string]uint16{"left": btnLeft, "right": btnRight, "middle": btnMiddle}[c.B]
			if code != 0 {
				press(mouse, code, c.Down)
			}
		case "wheel": // satuan: 1.0 = satu notch; y positif = scroll ke atas
			mouse.emit(
				event{evRel, relWheelHi, step(&hi.v, c.Y*120, 1)}, event{evRel, relHWheelHi, step(&hi.h, c.X*120, 1)},
				event{evRel, relWheel, step(&notch.v, c.Y, 1)}, event{evRel, relHWheel, step(&notch.h, c.X, 1)})
		case "key":
			if c.Code > 0 && c.Code <= maxKeyCode {
				press(kbd, uint16(c.Code), c.Down)
			}
		case "text":
			for _, r := range c.S {
				k, ok := keymap[r]
				if !ok {
					continue
				}
				if k.shift {
					press(kbd, keyShift, true)
				}
				press(kbd, k.code, true)
				press(kbd, k.code, false)
				if k.shift {
					press(kbd, keyShift, false)
				}
				time.Sleep(2 * time.Millisecond)
			}
		case "release":
			releaseAll()
		}
	}
}
