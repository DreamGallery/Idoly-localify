// Only the landscape ADV label uses this format. Its normal TMP material
// stays on the translation; a single registered preset serves the smaller
// reading, which would otherwise inherit an excessively thin outline.
namespace wide_dialogue {
bool readingMaterial(void* source) {
    static const auto find = methodInfo("Unity.TextMeshPro.dll", "TMPro", "MaterialReferenceManager", "TryGetMaterial", 2);
    static const auto add = methodInfo("Unity.TextMeshPro.dll", "TMPro", "MaterialReferenceManager", "AddFontMaterial", 2);
    static const auto instantiate = instantiateUnityObject();
    if (!find || !add || !instantiate || !unityObjectAlive(source)) return false;
    uint32_t hash = 0;
    for (char c : std::string_view("IPRUBY")) hash = hash * 33u ^ c;
    void* material = nullptr;
    void* error = nullptr;
    void* lookup[] = {&hash, &material};
    runtimeInvoke(find, nullptr, lookup, &error);
    if (error) return false;
    if (!material) {
        void* args[] = {source};
        void* clone = runtimeInvoke(instantiate, nullptr, args, &error);
        if (error || !clone || !setCachedFontRetention(clone, true)) return false;
        // TMP reserves part of the SDF range for synthetic bold even when
        // the reading uses regular glyphs. Keep the outer edge short of
        // the atlas boundary so small glyphs have transparent corners.
        if (!setMaterialFloat(clone, "_WeightBold", 0.f) ||
            !setMaterialFloat(clone, "_Sharpness", 0.82f) ||
            !setMaterialFloat(clone, "_OutlineWidth", 0.45f) ||
            !setMaterialFloat(clone, "_FaceDilate", 0.465f)) {
            setCachedFontRetention(clone, false);
            return false;
        }
        void* registerArgs[] = {&hash, clone};
        runtimeInvoke(add, nullptr, registerArgs, &error);
        if (!error) runtimeInvoke(find, nullptr, lookup, &error);
        if (error || material != clone) {
            setCachedFontRetention(clone, false);
            return false;
        }
    }
    if (!unityObjectAlive(material)) return false;
    auto* atlas = materialTexture(source, "_MainTex");
    return atlas && (materialTexture(material, "_MainTex") == atlas ||
                     setMaterialTexture(material, "_MainTex", atlas));
}

void offset(void* rect, float dy) {
    static const auto set = methodInfo("UnityEngine.CoreModule.dll", "UnityEngine", "RectTransform", "set_anchoredPosition", 1);
    auto* box = readFontProperty(rect, "UnityEngine.CoreModule.dll", "UnityEngine", "RectTransform", "get_anchoredPosition");
    auto* pos = box && objectUnbox ? static_cast<float*>(objectUnbox(box)) : nullptr;
    if (!set || !pos) return;
    float target[] = {pos[0], pos[1]};
    target[1] = originalFontValue(rect, "wide_base_y", target[1]) + dy;
    void* args[] = {target};
    void* error = nullptr;
    runtimeInvoke(set, rect, args, &error);
}

void layout(void* self, bool paired) {
    auto* rect = readFontProperty(self, "UnityEngine.CoreModule.dll", "UnityEngine", "Component", "get_transform");
    offset(rect, paired ? 32.5f : 0.f);
    auto* parent = readFontProperty(rect, "UnityEngine.CoreModule.dll", "UnityEngine", "Transform", "get_parent");
    static const auto find = methodInfo("UnityEngine.CoreModule.dll", "UnityEngine", "Transform", "Find", 1);
    if (!parent || !find || !stringNew) return;
    void* error = nullptr;
    void* child[] = {stringNew("Name Label")};
    auto* nameRect = runtimeInvoke(find, parent, child, &error);
    if (error || !nameRect) return;
    offset(nameRect, paired ? 22.f : 0.f);
    auto* name = getComponentByType(nameRect, "Unity.TextMeshPro.dll", "TMPro", "TMP_Text");
    auto* spacing = readFontProperty(name, "Unity.TextMeshPro.dll", "TMPro", "TMP_Text", "get_characterSpacing");
    static const auto set = methodInfo("Unity.TextMeshPro.dll", "TMPro", "TMP_Text", "set_characterSpacing", 1);
    if (!set || !spacing || !objectUnbox) return;
    float value = originalFontValue(name, "wide_base_spacing", *static_cast<float*>(objectUnbox(spacing)));
    if (paired) value = std::max(value, 12.f);
    void* args[] = {&value};
    runtimeInvoke(set, name, args, &error);
}
} // namespace wide_dialogue

Il2CppString* styleWideDialogue(void* self, Il2CppString* line, bool paired) {
    auto* baseline = fontBaseline(self);
    if (!baseline) return line;
    if (baseline->wideDialogue != paired) {
        wide_dialogue::layout(self, paired);
        baseline->wideDialogue = paired;
    }
    if (!paired || !usesIndependentFontRouting() || !translations.options().fontEnabled || !stringNew) return line;
    if (!baseline->storyOutlineMaterial) {
        const bool useReplacement = true;
        updateFont(self, false, &useReplacement);
    }
    if (!wide_dialogue::readingMaterial(baseline->storyOutlineMaterial)) return line;
    auto text = utf8(line);
    auto split = text.find('\n');
    if (split == std::string::npos) return line;
    text.insert(split, "</material>");
    text.insert(0, "<material=IPRUBY>");
    auto* styled = stringNew(text.c_str());
    return styled ? styled : line;
}
