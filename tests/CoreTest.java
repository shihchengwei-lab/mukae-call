import dev.pixelprobe.MuLaw;
import dev.pixelprobe.Pcm;
import java.util.Arrays;
import dev.pixelprobe.ProbeOptions;
public final class CoreTest {
 private static int count;
 private static void check(boolean value) { count++; if(!value) throw new AssertionError("check "+count); }
 public static void main(String[] args) {
  for (String mode : new String[]{"diagnose", "capture", "inject", "duplex"}) {
   boolean needsConsent = !mode.equals("diagnose");
   ProbeOptions options = ProbeOptions.forDiagnostic(mode, needsConsent);
   check(options.captures() == (mode.equals("capture") || mode.equals("duplex")));
   check(options.injects() == (mode.equals("inject") || mode.equals("duplex")));
   try { ProbeOptions.forDiagnostic(mode, !needsConsent); throw new AssertionError(mode); }
   catch (IllegalArgumentException expected) { count++; }
  }
  byte[] tone=Pcm.tone(0,8000,8000);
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
