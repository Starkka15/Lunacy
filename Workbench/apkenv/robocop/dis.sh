cd "$(dirname "$0")"
file apkenv
arm-linux-gnueabi-nm -n apkenv > nm.txt
for a in 65ed0 6e518 5ded0; do
  t=$((16#$a))
  echo "== $a in: $(awk -v t=$t '{v=strtonum("0x"$1); if (v<=t && ($2=="T"||$2=="t")) l=$3} END{print l}' nm.txt)"
  arm-linux-gnueabi-objdump -d --start-address=$((t-40)) --stop-address=$((t+4)) apkenv | grep -E "^ +[0-9a-f]+:" 
done
