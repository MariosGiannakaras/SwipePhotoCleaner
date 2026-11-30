// Optional host-only labeled strict-copy benchmark. Uses the same corpus as
// SimilarityEmbeddingBenchmark, but only same-source original/JPEG/resize
// pairs are positives. AWT decoding differs from Android ImageDecoder.
import com.marios.swipephotocleaner.core.*;
import java.awt.*;import java.awt.image.*;import javax.imageio.ImageIO;import java.nio.file.*;import java.util.*;import java.util.List;
public class SimilarityPhotoCopyBenchmark {
 record R(int[] pixels,int w,int h,int side){}
 record S(String id,String variant,R r,VisualFingerprint fp){}
 static R bound(BufferedImage im,int limit){
  int side=Math.max(im.getWidth(),im.getHeight()); double r=Math.min(1,(double)limit/side);
  int w=(int)Math.round(im.getWidth()*r),h=(int)Math.round(im.getHeight()*r);
  var b=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);var g=b.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(im,0,0,w,h,null);g.dispose();
  return new R(b.getRGB(0,0,w,h,null,0,w),w,h,side);
 }
 static R resize(R a,int w,int h){
  var im=new BufferedImage(a.w,a.h,BufferedImage.TYPE_INT_RGB);im.setRGB(0,0,a.w,a.h,a.pixels,0,a.w);
  var b=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB); var g=b.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(im,0,0,w,h,null);g.dispose();return new R(b.getRGB(0,0,w,h,null,0,w),w,h,a.side);
 }
 static R coarse(R a){double r=Math.min(1,96.0/Math.max(a.w,a.h));return resize(a,(int)Math.round(a.w*r),(int)Math.round(a.h*r));}
 static PhotoDifference.Result compare(R a,R b){if(Math.abs((double)a.w/a.h/((double)b.w/b.h)-1)>.015)return null;
  return PhotoDifference.INSTANCE.compare(a.pixels,resize(b,a.w,a.h).pixels,a.w,a.h,()->kotlin.Unit.INSTANCE,false);}
 static boolean old(R a,R b){var x=compare(a,b);if(x!=null&&!x.getStrongLocalPatch()&&x.getChangedFraction()<=.06&&x.getMeanResidual()<=5.0)return true;
  if((double)Math.max(a.side,b.side)/Math.min(a.side,b.side)<1.25)return false;
  x=compare(coarse(a),coarse(b));return x!=null&&!x.getStrongLocalPatch()&&x.getChangedFraction()<=.07&&x.getMeanResidual()<=6.5;
 }
 static boolean now(R a,R b){return VisualCopy.INSTANCE.verify(a.pixels,a.w,a.h,a.side,b.pixels,b.w,b.h,b.side,()->kotlin.Unit.INSTANCE);}
 public static void main(String[] args)throws Exception{
  var root=Path.of(args[0]);var items=new ArrayList<S>();
  for(var line:Files.readAllLines(root.resolve("manifest.tsv"))){var x=line.split("\t");var im=ImageIO.read(root.resolve(x[2]).toFile());var id=x[2].substring(0,x[2].length()-x[1].length()-5);items.add(new S(id,x[1],bound(im,224),SimilarityEmbeddingBenchmark.fp(im)));}
  var totals=new int[8];var variants=new TreeMap<String,int[]>();
  var strict=Set.of("original","jpeg85","small45");
  for(int i=0;i<items.size();i++)for(int j=i+1;j<items.size();j++){
   var a=items.get(i);var b=items.get(j);boolean truth=a.id.equals(b.id)&&strict.contains(a.variant)&&strict.contains(b.variant);if(truth)totals[0]++;else totals[1]++;
   if(!PhotoSimilarity.INSTANCE.visualMatch(a.fp,b.fp,false))continue;totals[2]++;
   boolean old=old(a.r,b.r),now=now(a.r,b.r),reverse=now(b.r,a.r);
   if(now!=reverse)totals[7]++;if(old)totals[truth?3:4]++;if(now)totals[truth?5:6]++;
   if(a.id.equals(b.id)){var v=variants.computeIfAbsent(a.variant+"/"+b.variant,k->new int[4]);v[0]++;if(old)v[1]++;if(now)v[2]++;if(truth)v[3]++;}
   if(now&&!truth)System.out.println("FALSE "+a.id+"/"+a.variant+" "+b.id+"/"+b.variant);
  }
  System.out.println("truthPositive,negative,candidates,oldTP,oldFP,newTP,newFP,asymmetry="+Arrays.toString(totals));variants.forEach((k,v)->System.out.println(k+" "+Arrays.toString(v)));
 }
}
