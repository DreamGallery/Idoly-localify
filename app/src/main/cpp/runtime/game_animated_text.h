#pragma once
#include <string_view>

namespace game_animated_text {
inline bool endsWithPath(std::string_view path, std::string_view suffix) {
    if (path.size() < suffix.size()) return false;
    const auto start = path.size() - suffix.size();
    return (start == 0 || path[start - 1] == '/') && path.substr(start) == suffix;
}

// Dice fades individual glyphs. Live animates several copies of the score
// label and measures their widths as the digits roll and the unit appears.
// These meshes, including their font and material, belong to the game.
template <typename PathProvider>
bool preservesOriginal(std::string_view objectName, PathProvider pathProvider) {
    if (objectName == "Serif")
        return endsWithPath(pathProvider("SpeechBubble"),
            "DiceWindow(Clone)/DiceStoryScreen(Clone)/ScreenCanvas/ScreenRoot/"
            "SpeechBubbleRoot/SpeechBubble/Serif");
    if (objectName == "Score")
        return endsWithPath(pathProvider("Scaler"),
            "Live/LiveUI/UICanvas/PortraitUI/UIRect/SpScoreContainer/SpScore/Scaler/Score");
    if (objectName != "Label") return false;

    const auto path = pathProvider("Score");
    constexpr std::string_view label = "/AnimationBone/InfoAnchorContainer/InfoAnchor/ScoreAnchor/Score/Label";
    std::string_view view(path);
    if (view.size() <= label.size() || view.substr(view.size() - label.size()) != label) return false;
    view.remove_suffix(label.size());
    // The template and each lane's pooled instance have different names.
    const auto instance = view.rfind('/');
    return instance != std::string_view::npos && instance + 1 < view.size() &&
        endsWithPath(view.substr(0, instance), "Live/LiveUI/UICanvas/PortraitUI/UIRect/SkillCardCutinContainer");
}
}
