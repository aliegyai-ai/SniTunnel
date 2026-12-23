# معمل «الباب» قدّام ws80 (problems.md #119)

نموذج دراسة، **مش على الخادم ولا في البناء**. `main.go` = الباب، `ws80.py` = نسخة بنفس شكل الموزّع (مش ملف الخادم نفسه)، و`t.py` = الحالات.

```
cd lab/port80-door && go build -o door . && export XRAY=/path/to/xray     # root + iptables
python3 t.py old1 | old2 | new | tight | live | local | real | rep1
```
