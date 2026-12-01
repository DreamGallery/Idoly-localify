"""Check that Android can consume the exact attachment produced by the publisher."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from zipfile import ZipFile

from host_android_json import json_sources
from phone_subtitle_payload import pack

ROOT = Path(__file__).resolve().parents[1]


class PhoneSubtitleJavaTests(unittest.TestCase):
    def test_runtime_reads_publisher_output_and_rejects_mismatched_timing(self):
        sdk = Path(os.environ.get('ANDROID_HOME', Path.home() / 'Library/Android/sdk'))
        sources = sorted((sdk / 'sources').glob('android-*/org/json'))
        jdk = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
        if not sources or not (jdk / 'bin/javac').is_file():
            self.skipTest('Android SDK sources and JDK required')
        with tempfile.TemporaryDirectory() as directory:
            temp = Path(directory)
            root = temp / 'phone'
            for language, asset, text in (('orig', 'tel-test', '電話'), ('zh-Hans', 'tel-test', '电话'),
                                          ('orig', 'tel-original', '電話')):
                path = root / language / 'ai' / (asset + '.json')
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(json.dumps([{'startMs': 10, 'endMs': 200, 'text': text},
                                            {'startMs': 201, 'endMs': 600, 'text': text}]))
            archive = temp / 'valid.zip'
            archive.write_bytes(pack(root))
            invalid = temp / 'invalid.zip'
            with ZipFile(archive) as src, ZipFile(invalid, 'w') as dst:
                for name in src.namelist():
                    data = src.read(name)
                    if name.startswith('zh-Hans/'):
                        data = data.replace(b'201', b'210')
                    dst.writestr(name, data)
            inputs = json_sources(sources, temp)
            inputs.extend([ROOT / 'app/src/main/java/io/github/dreamgallery/idoly/localify/PhoneSubtitlePack.java',
                           ROOT / 'tools/java-tests/PhoneSubtitlePackTest.java'])
            subprocess.run([jdk / 'bin/javac', '-d', temp, *inputs], check=True)
            subprocess.run([jdk / 'bin/java', '-cp', temp, 'io.github.dreamgallery.idoly.localify.PhoneSubtitlePackTest',
                            archive, invalid], check=True)
