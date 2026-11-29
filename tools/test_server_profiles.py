"""Test the production profile registry and restart journal without touching any device account."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

if __package__:
    from .host_android_json import json_sources
else:
    from host_android_json import json_sources

ROOT = Path(__file__).resolve().parents[1]


class ServerProfilesTests(unittest.TestCase):
    def test_profiles_and_storage(self):
        sdk = Path(os.environ.get('ANDROID_HOME', Path.home() / 'Library/Android/sdk'))
        jdk = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
        sources = sorted((sdk / 'sources').glob('android-*/org/json'))
        jars = sorted((sdk / 'platforms').glob('android-*/android.jar'))
        compiled = list((ROOT / 'app/build/intermediates/javac/debug').glob('*/classes'))
        if not sources or not jars or not compiled:
            self.skipTest('Install Android SDK sources and assembleDebug first')
        scratch = ROOT / '.agent-local/test-runtime'
        scratch.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=scratch) as directory:
            temp = Path(directory)
            inputs = json_sources(sources, temp)
            inputs.append(str(ROOT / 'tools/java-tests/ServerProfilesTest.java'))
            cp = os.pathsep.join(map(str, [temp, compiled[0], jars[-1]]))
            subprocess.run([str(jdk / 'bin/javac'), '-cp', cp, '-d', directory, *inputs], check=True)
            subprocess.run([str(jdk / 'bin/java'), '-ea', '-cp', cp,
                            'io.github.dreamgallery.idoly.localify.ServerProfilesTest', directory], check=True)


if __name__ == '__main__':
    unittest.main()
