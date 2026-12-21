"""Run the local package and provenance tests, including hyphenated filenames."""
from pathlib import Path
import runpy, unittest
root=Path(__file__).resolve().parent
suite=unittest.TestSuite()
for name in ('test-product-receipt','test-archive-handoff','test-checkout','test-packaged-camera','test-package','test-unsigned-bundle','test-welcome-locales'):
    ns=runpy.run_path(str(root/(name+'.py')))
    cases=[cls for cls in ns.values() if isinstance(cls,type) and issubclass(cls,unittest.TestCase) and cls is not unittest.TestCase]
    tests=unittest.TestSuite(unittest.defaultTestLoader.loadTestsFromTestCase(cls) for cls in cases)
    if tests.countTestCases()==0:raise RuntimeError('No tests collected: '+name)
    suite.addTests(tests)
runpy.run_path(str(root/'test-app-cases.py'))
if not unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful():raise SystemExit(1)
