# معمل «التنزيل المتوازي» (problems.md #118)

نموذج دراسة، **مش جوه التطبيق ولا البناء ولا الخادم**. `bond.go` = العميل والخادم، و`lab.py`/`sc.py` = الشبكة الوهمية والحالات.

```
cd lab/parallel-download
go build -o bond . && (cd meter && go build -o ../tool.bin .) && (cd ../../.github/scripts/voda_lab && go build -o "$OLDPWD/lab" .)
export XRAY=/path/to/xray HYSTERIA=/path/to/hysteria      # root ومحتاج /dev/net/tun
python3 sc.py speed real | small real | fault one|three|blink | cut x | speed line|uneven|loss
python3 dual.py sum | dead | weak | good      # واي فاي + داتا
python3 conns.py                              # كام اتصال بيوصل للخادم
```
