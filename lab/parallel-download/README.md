# معمل «التنزيل المتوازي» (problems.md #118)

نموذج دراسة، **مش جوه التطبيق ولا البناء ولا الخادم**. `bond.go` = العميل والخادم، و`lab.py`/`sc.py` = الشبكة الوهمية والحالات.

```bash
bash lab/app/lab.sh setup && bash lab/app/lab.sh engines && export LAB_BIN=$PWD/lab/app/out/bin KEEPER=$PWD/lab/app/out/bin/keeper      # root ومحتاج /dev/net/tun
cd lab/parallel-download
python3 mix.py x1 all 20 2 400 4              # keeper الحقيقي: رفع وتنزيل وصفحات مع بعض (#124)
python3 sc.py speed real | small real | fault one|three|blink | cut x | speed line|uneven|loss
python3 dual.py sum | dead | weak | good      # واي فاي + داتا
python3 conns.py                              # كام اتصال بيوصل للخادم
```

`KEEPER` = برنامج التطبيق والخادم (`native/keeper`). من غيره بيشتغل النموذج القديم `bond.go`: ‏`go build -o "$LAB_BIN/bond" .`. وطرق `hy` محتاجة `HYSTERIA=/path/to/hysteria`. `lab.py` هو الشبكة الوهمية اللي كل المعامل هنا بتستخدمها.
