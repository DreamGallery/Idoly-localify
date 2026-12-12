"""Run the runtime reader against real publisher output, without a device."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import dialogue_payload as subtitles
from host_android_json import json_sources

ROOT = Path(__file__).resolve().parents[1]


class DialogueTests(unittest.TestCase):
    def test_cross_language_payload(self):
        sdk = Path(os.environ.get('ANDROID_HOME', Path.home() / 'Library/Android/sdk'))
        sources = sorted((sdk / 'sources').glob('android-*/org/json'))
        jdk = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
        if not sources or not (jdk / 'bin/javac').is_file():
            self.skipTest('Android SDK sources and JDK required')
        with tempfile.TemporaryDirectory() as directory:
            temp = Path(directory)
            (temp / "adv_story.csv").write_text("id,text,trans\n1,春だ,春天\n2,はい,好\n3,ええ,好\n4,（本当）,（真的）\n5,長い言葉,二十个字之后请务必避免直接超过选择项边缘的情况\n6,――バイト先,――打工地点\n7,朝だ\\n外へ\\n行こう,早上了\\n出门\\n走吧\n")
            for lang, home, message in (("orig", "{user}さんこんにちは", "ごきげんよう"),
                                        ("zh-Hans", "{user}你好", "你好")):
                folder = temp / lang
                folder.mkdir()
                for name, field, line in (("HomeTalkCallPattern", "characterArrivalText", home),
                                          ("Message", "1.text", message)):
                    fields = {field: line}
                    if name == "Message":
                        answer = "こんにちは" if lang == "orig" else "你好"
                        fields.update({"2.text": answer, "2.choiceText": answer})
                        sample = (["{user}さん？", "{user}さんも行く？", "知りませんか？", "知らないんですか？"]
                                  if lang == "orig" else ["{user}？", "{user}也去？", "您不知道吗？", "您不知道吗？"])
                        fields.update({f"{i}.text": v for i, v in enumerate(sample, start=3)})
                        fields["7.text"] = "OK？"
                        fields["8.text"] = "{user}さんも？" if lang == "orig" else "{user}也是？"
                        fields["9.text"] = "{user}さんもなの？" if lang == "orig" else "{user}也是？"
                    (folder / (name + ".json")).write_text(json.dumps({"id": fields}))
            track = temp / "movies/wide/mov_adv_demo.json"
            track.parent.mkdir(parents=True)
            row = dict(startMs=100, endMs=600, original="花だ", text="花")
            track.write_text(json.dumps([row]))
            intro = temp / "movies/tall-in/mov_adv_intro.json"
            intro.parent.mkdir()
            intro.write_text(json.dumps([row]))
            output = subtitles.pack(temp, ["adv_story"], temp, temp / "movies")
            self.assertEqual(output, subtitles.pack(temp, ["adv_story"], temp, temp / "movies"))
            (temp / subtitles.NAME).write_bytes(output)
            log = temp / "Log.java"
            log.write_text('package android.util; public class Log {'
                           'public static int w(String t,String m,Throwable e){throw new AssertionError(e);} }')
            src = ROOT / 'app/src/main/java/io/github/dreamgallery/idoly/localify'
            subprocess.run([jdk / 'bin/javac', '-d', temp, *json_sources(sources, temp), log,
                            src / 'PhoneSubtitlePack.java', src / 'DialogueLines.java', src / 'DialoguePack.java',
                            ROOT / 'tools/java-tests/DialoguePackTest.java'], check=True)
            subprocess.run([jdk / 'bin/java', '-cp', temp,
                            'io.github.dreamgallery.idoly.localify.DialoguePackTest', temp], check=True)
            track.write_text(json.dumps([row, row]))
            with self.assertRaisesRegex(ValueError, "timing"):
                subtitles.pack(temp, ["adv_story"], temp, temp / "movies")

    def test_explicit_movie_tree_must_be_complete_and_unambiguous(self):
        with tempfile.TemporaryDirectory() as directory:
            temp = Path(directory)
            root = temp / "movie"
            def pack():
                return subtitles.pack(temp, [], temp, root)
            with self.assertRaisesRegex(ValueError, "Missing"):
                pack()
            (root / "wide").mkdir(parents=True)
            with self.assertRaisesRegex(ValueError, "Empty"):
                pack()
            movie = root / "wide/mov_adv_test.json"
            movie.write_text(json.dumps([dict(startMs=0, endMs=1, original="空", text="天空")]))
            (root / "tall-in").mkdir()
            duplicate = root / "tall-in" / movie.name
            duplicate.write_bytes(movie.read_bytes())
            with self.assertRaisesRegex(ValueError, "duplicate"):
                pack()
            duplicate.unlink()
            (root / "wide/mov_adv_link.json").symlink_to(movie)
            with self.assertRaisesRegex(ValueError, "Invalid"):
                pack()
