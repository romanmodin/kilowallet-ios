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

    def test_created_uuid_disambiguates_same_name(self):
        typ = "com.apple.CoreSimulator.SimDeviceType.iPhone-16-Plus"
        uid = "11111111-2222-4333-8444-555555555555"
        self.devices[RT].append(dict(row(MODEL,uid),deviceTypeIdentifier=typ))
        self.assertEqual(select(self.devices,RT,MODEL,typ,uid),(RT,MODEL,uid))
    def test_created_uuid_mismatch_rejected(self):
        typ = "com.apple.CoreSimulator.SimDeviceType.iPhone-16-Plus"
        uid = "11111111-2222-4333-8444-555555555555"
        cases=[dict(row(MODEL,uid),deviceTypeIdentifier="wrong"),
               dict(row("iPhone 16e",uid),deviceTypeIdentifier=typ),
               dict(row(MODEL,uid,False),deviceTypeIdentifier=typ)]
        for entry in cases:
            with self.subTest(entry=entry):
                with self.assertRaises(ValueError): select({RT:[entry]},RT,MODEL,typ,uid)
        with self.assertRaises(ValueError): select({NEXT:[dict(row(MODEL,uid),deviceTypeIdentifier=typ)]},RT,MODEL,typ,uid)
        with self.assertRaises(ValueError): select(self.devices,RT,MODEL,typ,"not-a-uuid")
        with self.assertRaises(ValueError): select(self.devices,RT,MODEL,typ,None)

if __name__ == "__main__":
    unittest.main()
