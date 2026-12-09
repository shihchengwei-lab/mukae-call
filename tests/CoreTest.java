import dev.pixelprobe.MuLaw;
import dev.pixelprobe.Pcm;
import java.util.Arrays;
import dev.pixelprobe.ProbeOptions;
public final class CoreTest {
 private static int count;
 private static void check(boolean value) { count++; if(!value) throw new AssertionError("check "+count); }
 private static void rejects(String... args) { count++; try { ProbeOptions.parse(args); } catch(IllegalArgumentException expected) { return; } throw new AssertionError("accepted unsafe args"); }
 public static void main(String[] args) {
  check(ProbeOptions.parse(new String[]{"diagnose"}).mode.equals("diagnose"));
  check(ProbeOptions.parse(new String[]{"duplex","--consenting-test-call","--seconds","10"}).captures());
  check(ProbeOptions.parse(new String[]{"inject","--seconds","3","--consenting-test-call"}).injects());
  for(String m:new String[]{"capture","inject","duplex"}) rejects(m);
  rejects("inject","--seconds","1","--consenting-test-call");
  rejects("duplex","--seconds","2","--consenting-test-call");
  rejects(); rejects("call"); rejects("inject","--consenting-test-call","--seconds","0");
  rejects("inject","--consenting-test-call","--seconds","11"); rejects("capture","--consenting-test-call","--seconds");
  rejects("capture","--consenting-test-call","--seconds","x"); rejects("diagnose","--seconds","2");
  rejects("diagnose","--consenting-test-call"); rejects("capture","--consenting-test-call","--consenting-test-call");
  rejects("capture","--consenting-test-call","--seconds","2","--seconds","3");
  byte[] tone=Pcm.tone(0,8000,8000);
  rejects("capture","--repeat-tone","--seconds","8","--consenting-test-call");
  rejects("inject","--repeat-tone","--seconds","6","--consenting-test-call");
  rejects("inject","--repeat-tone","--repeat-tone","--seconds","8","--consenting-test-call");
  check(ProbeOptions.parse(new String[]{"inject","--repeat-tone","--seconds","8","--consenting-test-call"}).repeatTone);
  byte[] repeated=Pcm.testTone(true);
  check(repeated.length==80000);
  for(int segment=0;segment<5;segment++) {
   byte[] part=java.util.Arrays.copyOfRange(repeated,segment*16000,(segment+1)*16000);
   check((segment%2==0) ? Pcm.peak(part,part.length)>1900 : Pcm.peak(part,part.length)==0);
  }
  check(tone.length==16000); check(Pcm.peak(tone,tone.length)<=2000); check(Pcm.peak(tone,tone.length)>1900);
  check(tone[0]==0 && tone[1]==0 && tone[15998]==0 && tone[15999]==0);
  check(Pcm.peak(new byte[]{0,-128},2)==32768);
  check(Pcm.peak(new byte[]{0,0},2)==0);
  count++; try { Pcm.peak(new byte[2],1); throw new AssertionError(); } catch(IllegalArgumentException expected) {}
  check(Arrays.equals(MuLaw.encode(new byte[]{0,0, 0,-128, -1,127, -1,-1},8),
          new byte[]{-1, 0, -128, 126}));
  check(Arrays.equals(MuLaw.decode(new byte[]{-1,0,-128,126}),
          new byte[]{0,0, -124,-126, 124,125, -8,-1}));
  System.out.println("PASS "+count+" Java core checks; does not validate Android audio.");
 }
}
