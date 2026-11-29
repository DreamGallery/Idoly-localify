"""Opt a dedicated LSPatch test wrapper into the local Firebase Auth emulator."""
from pathlib import Path
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile


RESOURCE = "res/xml/network_security_config.xml"


def with_loopback(wrapper: Path, work: Path, build_tools: Path, android_jar: Path) -> Path:
    # Refuse to replace a different policy. All existing trust anchors are preserved.
    tree = subprocess.check_output([build_tools / "aapt", "dump", "xmltree", wrapper, RESOURCE], text=True)
    lines = [re.sub(r" \(line=\d+\)$", "", line.rstrip()) for line in tree.splitlines()]
    if lines != [
        "E: network-security-config", "  E: base-config", "    E: trust-anchors",
        "      E: certificates", '        A: src="system" (Raw: "system")',
        "  E: debug-overrides", "    E: trust-anchors", "      E: certificates",
        '        A: src="user" (Raw: "user")',
    ]:
        raise ValueError("Unrecognized network security policy; review it before enabling loopback.")
    root = ET.Element("network-security-config")
    for element, anchor in (("base-config", "system"), ("debug-overrides", "user")):
        anchors = ET.SubElement(ET.SubElement(root, element), "trust-anchors")
        ET.SubElement(anchors, "certificates", src=anchor)
    local = ET.SubElement(root, "domain-config", cleartextTrafficPermitted="true")
    ET.SubElement(local, "domain", includeSubdomains="false").text = "127.0.0.1"
    xml = work / RESOURCE
    xml.parent.mkdir(parents=True, exist_ok=True)
    ET.ElementTree(root).write(xml, encoding="utf-8", xml_declaration=True)
    manifest = work / "AndroidManifest.xml"
    manifest.write_text('<manifest package="local.sumire.network"><application/></manifest>', encoding="utf-8")
    res = work / "compiled.zip"
    container = work / "resource.apk"
    subprocess.run([build_tools / "aapt2", "compile", "--dir", work / "res", "-o", res], check=True)
    subprocess.run([build_tools / "aapt2", "link", "-I", android_jar, "--manifest", manifest,
                    "-o", container, res], check=True)
    dest = work / "sumire-wrapper.apk"
    shutil.copyfile(wrapper, dest)
    # Preserve LSPatch's linked ZIP entry offsets and alignment. Only the resource
    # and central directory are appended. The caller signs the resulting wrapper.
    with ZipFile(container) as source, ZipFile(dest, "a") as target:
        previous = target.getinfo(RESOURCE)
        target.filelist.remove(previous)
        del target.NameToInfo[RESOURCE]
        target.writestr(RESOURCE, source.read(RESOURCE), compress_type=ZIP_DEFLATED)
    return dest
