import base64, os, socket, time, core

class Fake:
    def __init__(self): self.log=[]
    def move(self,dx,dy): self.log.append(("move",dx,dy))
    def click(self,w): self.log.append(("click",w))
    def button(self,w,d): self.log.append(("btn",w,d))
    def scroll(self,n): self.log.append(("scroll",n))
    def key(self,k): self.log.append(("key",k))
    def type_text(self,t): self.log.append(("type",t))
    def action(self,a,arg=""): self.log.append(("action",a,arg))

class FakeGame:
    kind="fake"
    def __init__(s,b): s.log=[]
    def stick(s,x,y): s.log.append(("stick",x,y))
    def button(s,n,d): s.log.append(("gb",n,d))
    def fire(s): s.log.append(("fire",))
    def release(s): s.log.append(("rel",))

reqs=[]; lasers=[]
f=Fake()
if os.path.exists("/tmp/rc_test.json"): os.remove("/tmp/rc_test.json")
s=core.Server(f,on_request=lambda i,n:reqs.append((i,n)),store_path="/tmp/rc_test.json",game_factory=FakeGame)
s.on_laser=lasers.append
s.start()
c=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); c.settimeout(1)
tx=lambda m:c.sendto(m.encode(),("127.0.0.1",core.PORT))
rx=lambda:c.recvfrom(512)[0].decode()
tx("RADC1|abc|HELLO|SM-R960"); assert rx().endswith("PENDING"); assert reqs==[("abc","SM-R960")]
tx("RADC1|abc|M|5|5"); time.sleep(.1); assert f.log==[]
s.decide("abc",True)
tx("RADC1|abc|HELLO|SM-R960"); assert rx().endswith("OK")
for m in ["M|5|-3","C|L","C|R","B|1","B|0","S|-1","K|NEXT","L|1","G|1","G|9"]: tx("RADC1|abc|"+m)
txt="سلام hello"; b=base64.b64encode(txt.encode()).decode()
tx(f"RADC1|abc|T|77|{b}"); tx(f"RADC1|abc|T|77|{b}")   # duplicate must be ignored
time.sleep(.3); print(f.log)
assert f.log==[("move",5,-3),("click","left"),("click","right"),("btn","left",True),("btn","left",False),
  ("scroll",-1),("key","NEXT"),("action","playpause",""),("type",txt)], f.log
assert lasers==[True]
tx("RADC1|abc|J|50|-100"); tx("RADC1|abc|P|F"); tx("RADC1|abc|P|A|1"); tx("RADC1|abc|MD|mouse"); time.sleep(.2)
assert s._game.log==[("stick",0.5,-1.0),("fire",),("gb","A",True),("rel",)], s._game.log
tx("RADC1|abc|H|72"); time.sleep(.1); assert s.current_bpm()==72
s.cfg["enter_after_type"]=True; f.log.clear(); tx("RADC1|abc|T|78|"+b); time.sleep(.1); assert f.log[-1]==("key","ENTER")
s.notify_watch("hi"); print(c.recvfrom(512)[0], c.recvfrom(512)[0])
s.speed=0.5; f.log.clear(); tx("RADC1|abc|M|1|1"); tx("RADC1|abc|M|1|1"); time.sleep(.2); assert f.log==[("move",1,1)], f.log
tx("RADC1|zzz|HELLO|x"); rx(); s.decide("zzz",False); tx("RADC1|zzz|HELLO|x"); assert rx().endswith("DENIED")
assert s.connected()==[("abc","SM-R960")] and s.away_seconds()==0
tx("RADC1|abc|BYE"); time.sleep(.1); assert s.connected()==[] and s.away_seconds()==0
s.save(); s.stop(); print("ALL OK")
