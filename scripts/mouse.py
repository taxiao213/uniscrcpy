#!/usr/bin/env python3
"""
GUI 鼠标事件模拟（自测用）：ctypes 直调 macOS CoreGraphics CGEvent，零依赖。
用法:
  python3 scripts/mouse.py click X Y          # 左键单击
  python3 scripts/mouse.py drag X1 Y1 X2 Y2   # 左键拖拽（分步 move，模拟真实拖动）
  python3 scripts/mouse.py doubleclick X Y    # 双击
"""
import ctypes, ctypes.util, sys, time

cg = ctypes.cdll.LoadLibrary(ctypes.util.find_library("CoreGraphics"))

kCGEventLeftMouseDown = 1
kCGEventLeftMouseUp = 2
kCGEventLeftMouseDragged = 6
kCGEventMouseMoved = 5
kCGHIDEventTap = 0

class CGPoint(ctypes.Structure):
    _fields_ = [("x", ctypes.c_double), ("y", ctypes.c_double)]

cg.CGEventCreateMouseEvent.restype = ctypes.c_void_p
cg.CGEventCreateMouseEvent.argtypes = [ctypes.c_void_p, ctypes.c_uint32, CGPoint, ctypes.c_uint32]
cg.CGEventPost.argtypes = [ctypes.c_uint32, ctypes.c_void_p]
cg.CGEventSetIntegerValueField.argtypes = [ctypes.c_void_p, ctypes.c_uint64, ctypes.c_int64]

def post(etype, x, y):
    ev = cg.CGEventCreateMouseEvent(None, etype, CGPoint(float(x), float(y)), 0)
    cg.CGEventPost(kCGHIDEventTap, ev)

def click(x, y):
    post(kCGEventMouseMoved, x, y); time.sleep(0.05)
    post(kCGEventLeftMouseDown, x, y); time.sleep(0.08)
    post(kCGEventLeftMouseUp, x, y)

def doubleclick(x, y):
    click(x, y); time.sleep(0.08)
    # 第二次按下带 clickState=2
    post(kCGEventLeftMouseDown, x, y); time.sleep(0.08)
    post(kCGEventLeftMouseUp, x, y)

def drag(x1, y1, x2, y2, steps=12):
    post(kCGEventMouseMoved, x1, y1); time.sleep(0.05)
    post(kCGEventLeftMouseDown, x1, y1); time.sleep(0.12)
    for i in range(1, steps + 1):
        x = x1 + (x2 - x1) * i / steps
        y = y1 + (y2 - y1) * i / steps
        post(kCGEventLeftMouseDragged, x, y)
        time.sleep(0.03)
    time.sleep(0.08)
    post(kCGEventLeftMouseUp, x2, y2)

if __name__ == "__main__":
    cmd = sys.argv[1]
    args = list(map(int, sys.argv[2:]))
    if cmd == "click":
        click(*args)
    elif cmd == "doubleclick":
        doubleclick(*args)
    elif cmd == "drag":
        drag(*args)
    else:
        sys.exit(f"unknown cmd {cmd}")
    print(f"done: {cmd} {args}")
