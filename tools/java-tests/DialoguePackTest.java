package io.github.dreamgallery.idoly.localify;

import java.io.File;

public final class DialoguePackTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        File archive = new File(dir, DialoguePack.NAME);
        DialoguePack.validate(archive);
        File pending = new File(dir, "pending.zip");
        check(archive.renameTo(pending));
        DialoguePack.configure(dir);
        check(DialoguePack.annotate("ordinary", "好") == null);
        DialoguePack.selectStory("adv_story.txt");
        check(DialoguePack.annotate("ordinary", "春天") == null);
        check(DialoguePack.annotate("message", "你好") == null);
        check(pending.renameTo(archive));
        DialoguePack.invalidate();
        String lines = DialoguePack.annotate("ordinary", "春\n天");
        check(lines.contains("春だ") && lines.indexOf("春だ") < lines.indexOf("春\n天"));
        check(lines.contains("<cspace=0.06em>春だ</cspace>"));
        String wide = DialoguePack.annotate("wide", "春天");
        check(wide.replaceAll("<[^>]+>", "").equals("春だ\n春天"));
        check(wide.contains("<line-height=1.05em>") && wide.contains("<cspace=-0.015em>"));
        check(DialoguePack.annotate("wide", "真的").contains("本当"));
        check(DialoguePack.annotate("wide", "好") == null);
        check(!DialoguePack.annotate("love", "春天").contains("cspace"));
        check(DialoguePack.annotate("love", "春天").contains("春だ"));
        String grouped = DialoguePack.annotate("love", "早上了\n出门\n走吧");
        check(grouped.replaceAll("<[^>]+>", "").equals("朝だ\n早上了\n外へ\n出门\n行こう\n走吧"));
        check(grouped.contains("<size=24>朝だ") && grouped.contains("<size=40>早上了"));
        check(grouped.startsWith("<pos=36>"));
        check(!DialogueLines.format("love", "すごく長い日文", "短").contains("<pos="));
        check(DialogueLines.format("home", "あ\nい\nう\nえ", "甲\n乙\n丙\n丁").split("\n").length == 6);
        String longChat = DialogueLines.format("message", "長い文章です", "超过一段的长消息不能出现任何缺字或者意外截断");
        check(longChat.equals(DialogueLines.format("measure", "長い文章です", "超过一段的长消息不能出现任何缺字或者意外截断")));
        check(longChat.split("\n").length > 2);
        check(DialoguePack.annotate("love", "⸺打工地点").contains("――バイト先"));
        check(DialoguePack.annotate("choice", "好") == null);
        String[] home = DialoguePack.annotate("home", "小林\n你好").replaceAll("<[^>]+>", "").split("\n");
        check(home.length == 4 && (home[0] + home[2]).equals("小林さんこんにちは"));
        check(home[1].equals("小林") && home[3].equals("你好"));
        String bubble = DialoguePack.annotate("homeBubble", "小林你好");
        check(bubble.contains("<size=17>小林さんこんにちは") && bubble.contains("<size=28>小林你好"));
        check(bubble.contains("<line-height=35>"));
        check(DialoguePack.annotate("message", "你好").contains("ごきげんよう"));
        check(DialoguePack.annotate("message", "您不知道吗？") == null);
        check(DialoguePack.annotate("message", "小林也是？") == null);
        check(DialoguePack.annotate("message", "OK？") == null);
        check(DialoguePack.annotate("message", "A B也去？").contains("A Bさんも行く？"));
        check(DialoguePack.annotate("reply", "你好").contains("こんにちは"));
        check(DialoguePack.annotate("ordinary", "真的").contains("本当"));
        check(DialoguePack.annotate("love", "二十个字之后请务必避免直接超过选择项边缘的情况").split("\n").length > 2);
        check(DialoguePack.annotate("home", "你好") == null);
        check(DialoguePack.annotate("home", "<b>小林</b>你好") == null);
        DialoguePack.selectStory("adv_other.txt");
        check(DialoguePack.annotate("ordinary", "春天") == null);
        DialoguePack.Movie movie = DialoguePack.movie("mov_adv_demo");
        check(movie != null && movie.cues[0].end == 600 && movie.cues[0].text.equals("花"));
        check(movie.aspect == 16f / 9);
        DialoguePack.Movie intro = DialoguePack.movie("mov_adv_intro");
        check(intro != null && intro.aspect == 9f / 16 && intro.cues[0].text.equals("花"));
        check(DialoguePack.movie("../HomeTalk") == null);
    }
}
