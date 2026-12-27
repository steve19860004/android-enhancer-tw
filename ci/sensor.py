#!/usr/bin/env python3
"""用模擬器主控台快速餵感測器數據：sensor.py chop|walk|twist|down|up"""
import math, os, socket, sys, time
s = socket.create_connection(("localhost", 5554)); s.recv(4096)
tok = open(os.path.expanduser("~/.emulator_console_auth_token")).read().strip()
def cmd(c): s.sendall((c + "\n").encode())
cmd("auth " + tok); time.sleep(.2)
def acc(x, y, z): cmd(f"sensor set acceleration {x:.2f}:{y:.2f}:{z:.2f}")
def gyro(x, y, z): cmd(f"sensor set gyroscope {x:.2f}:{y:.2f}:{z:.2f}")
m = sys.argv[1]
if m in ("chop", "walk", "twist"):
    cmd("sensor set proximity 5"); acc(0, 9.8, 0); time.sleep(2)
    for i in range(60):
        t = i * .025
        if m == "chop" and t < 1.2: acc(45 * math.sin(2 * math.pi * 2.5 * t), 9.8, 0)
        elif m == "walk": acc(4 * math.sin(6 * t), 9.8 + 7 * math.sin(12 * t), 3)
        elif m == "twist" and t < 1.2: gyro(0, 12 * math.sin(2 * math.pi * 2.5 * t), 0)
        else: acc(0, 9.8, 0); gyro(0, 0, 0)
        time.sleep(.025)
    acc(0, 9.8, 0); gyro(0, 0, 0)
elif m == "down": cmd("sensor set proximity 0"); acc(0, 0, -9.8)
elif m == "up": cmd("sensor set proximity 5"); acc(0, 6, 7.5)
time.sleep(.3)
