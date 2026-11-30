// Host-only comparison on the labeled public-photo corpus. Uses the production
// difference/registration algorithms with approximate AWT source decoding.
// Compile with SimilarityPhotoCopyBenchmark and SimilarityEmbeddingBenchmark.
import com.marios.swipephotocleaner.core.*;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.util.*;
public class SimilarityHeatmapBenchmark {
 public static void main(String[] args)throws Exception{
  var root=Path.of(args[0]); var scenes=new LinkedHashMap<String,Map<String,SimilarityPhotoCopyBenchmark.R>>();
  for(var line:Files.readAllLines(root.resolve("manifest.tsv"))){var x=line.split("\t");var id=x[2].substring(0,x[2].length()-x[1].length()-5); var im=ImageIO.read(root.resolve(x[2]).toFile());scenes.computeIfAbsent(id,k->new HashMap<>()).put(x[1],SimilarityPhotoCopyBenchmark.bound(im,384));}
  var counts=new TreeMap<String,int[]>();long t=System.nanoTime();
  for(var scene:scenes.entrySet()){
   var a=scene.getValue().get("original");
   for(var variant:List.of("jpeg85","small45","brightness","local-edit","shift","rotate4","rotate90","crop")){
    var b=scene.getValue().get(variant); int[] mask=null; var direct=PhotoDifference.INSTANCE.compare(a.pixels(),SimilarityPhotoCopyBenchmark.resize(b,a.w(),a.h()).pixels(),a.w(),a.h(),()->kotlin.Unit.INSTANCE,true);
    if(Math.abs(((double)a.w()/a.h())/((double)b.w()/b.h())-1)>.015)direct=null;
    var countsV=counts.computeIfAbsent(variant,k->new int[4]);countsV[0]++;
    if(direct!=null){countsV[1]++;mask=direct.getFirst();}
    else{var g=PhotoRegistration.INSTANCE.compare$main(a.pixels(),a.w(),a.h(),b.pixels(),b.w(),b.h(),()->kotlin.Unit.INSTANCE);if(g!=null){countsV[2]++;mask=g.getFirst();}}
    if(mask!=null && variant.equals("local-edit")){int i=0,inside=0,outside=0;for(int y=0;y<a.h();y++)for(int x=0;x<a.w();x++){if(mask[i++]!=0){if(x>=a.w()*.40&&x<=a.w()*.57&&y>=a.h()*.40&&y<=a.h()*.57)inside++;else outside++;}}if(inside>0&&outside<=inside/2)countsV[3]++;}
   }
  }
  counts.forEach((k,v)->System.out.println(k+" total/direct/fallback/local="+Arrays.toString(v)));
  System.out.println("HEATMAP_HOST_MS="+(System.nanoTime()-t)/1_000_000);
 }
}
