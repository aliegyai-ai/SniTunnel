import sys
from sc import *
def one(tag):
    with Lab(tag+"ab",**SC["real"]) as l:
        return tag+" x1 "+l.do("get",BD,U,1,10)+"\n"+tag+" x8 "+l.do("get",BD,U,8,8)+"\n"+tag+" page "+l.do("page",BD,ORG,24)
print(one(sys.argv[1]),flush=True)
