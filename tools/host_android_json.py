"""Compile the installed Android JSON sources for host-side tests."""
import re


def json_sources(sources, temp):
    inputs = []
    # Reuse the installed SDK JSON implementation; strip platform-only
    # annotations so these production validators can run on the host JVM.
    for source in sources[-1].glob('*.java'):
        text = source.read_text()
        text = re.sub(r'^import (?:static )?(?:android\.|libcore\.).*;\n', '', text, flags=re.M)
        text = re.sub(r'@(?:UnsupportedAppUsage|NonNull|Nullable)\b', '', text)
        text = re.sub(r'@SystemApi\([^)]*\)', '', text)
        target = temp / source.name
        target.write_text(text)
        inputs.append(str(target))
    return inputs
