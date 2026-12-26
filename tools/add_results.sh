#!/bin/sh
# Put a clip's analysis on the results page. Usage: tools/add_results.sh <folder> [server]
# The folder is named after the clip (20261216_173742) and holds path.jpg and numbers.json,
# and overlay.json for the phone if there is one. Running it again replaces them.
set -eu
dir=${1%/}; server=${2:-atlantis}; stem=$(basename "$dir")
echo "$stem" | grep -Eq '^[0-9]{8}_[0-9]{6}(_[0-9]+)?$' || { echo "not a clip name: $stem" >&2; exit 1; }
python3 -m json.tool "$dir/numbers.json" >/dev/null
[ -s "$dir/path.jpg" ] || { echo "no $dir/path.jpg" >&2; exit 1; }
files="numbers.json path.jpg"
if [ -f "$dir/overlay.json" ]; then python3 -m json.tool "$dir/overlay.json" >/dev/null; files="$files overlay.json"; fi
# Unpacked beside its place and moved in file by file, so the page never shows half a picture.
# $files is a fixed list of names without spaces; $stem was checked above.
tar -C "$dir" --mode=u=rw,go=r -cf - $files | ssh "$server" "set -eu; d=motcap-results/$stem; mkdir -p \$d/.new
tar -C \$d/.new -xf -; for f in $files; do mv -f \$d/.new/\$f \$d/\$f; done; rmdir \$d/.new"
echo "added $stem"
