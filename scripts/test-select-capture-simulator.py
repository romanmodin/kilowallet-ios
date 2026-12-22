import unittest
import runpy
from pathlib import Path
select = runpy.run_path(str(Path(__file__).with_name("select-capture-simulator.py")))["select"]
RT = "com.apple.CoreSimulator.SimRuntime.iOS-26-2"
NEXT = "com.apple.CoreSimulator.SimRuntime.iOS-26-3"
MODEL = "iPhone 16 Plus"
def row(name, udid, available=True):
    return dict(name=name, udid=udid, isAvailable=available)

class CaptureSelectionTest(unittest.TestCase):
    def setUp(self):
        self.devices = {RT:[row(MODEL,"approved"),row("iPhone 16","small")],
                        NEXT:[row(MODEL,"wrong-runtime")]}
    def test_exact_even_if_order_changes(self):
        self.assertEqual(select(self.devices,RT,MODEL),(RT,MODEL,"approved"))
        self.devices[RT].reverse()
        self.assertEqual(select(self.devices,RT,MODEL),(RT,MODEL,"approved"))
    def test_missing_pin_does_not_fall_back(self):
        self.devices[RT] = [row("iPhone 16","small")]
        with self.assertRaises(ValueError): select(self.devices,RT,MODEL)
    def test_unavailable_pin_does_not_fall_back(self):
        self.devices[RT][0]["isAvailable"] = False
        with self.assertRaises(ValueError): select(self.devices,RT,MODEL)
    def test_duplicate_pin_does_not_guess(self):
        self.devices[RT].append(row(MODEL,"duplicate"))
        with self.assertRaises(ValueError): select(self.devices,RT,MODEL)
    def test_partial_pin_fails(self):
        for runtime,model in ((RT,None),(None,MODEL)):
            with self.assertRaises(ValueError): select(self.devices,runtime,model)
    def test_legacy_selection_for_manual_use(self):
        self.assertEqual(select(self.devices),(NEXT,MODEL,"wrong-runtime"))

if __name__ == "__main__":
    unittest.main()
