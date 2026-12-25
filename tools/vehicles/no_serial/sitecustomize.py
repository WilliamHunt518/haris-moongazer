"""Python reads this file by itself when it starts, because no_real_drones.py puts its folder on PYTHONPATH. From then on this
Python, and every one it starts, sees no serial ports and can't open one. A drone on USB or on a radio is a serial port."""
try:
    import serial
    from serial.tools import list_ports
except ImportError:
    pass                                        # without pyserial nothing here can open one anyway
else:
    def refused(self, *_, **__):
        raise serial.SerialException("%s is not opened: this is a check, and checks never touch a real drone" % self.name)

    serial.Serial.open = refused
    list_ports.comports = lambda *_, **__: []

if __name__ == "sitecustomize":                 # read by Python itself, which stops at the first one: any other still gets its turn
    import runpy
    import sys
    from pathlib import Path
    for folder in sys.path:
        other = Path(folder or ".") / "sitecustomize.py"
        if other.is_file() and not other.samefile(__file__):
            runpy.run_path(str(other), run_name="sitecustomize")
            break
