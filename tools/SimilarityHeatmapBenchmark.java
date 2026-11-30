// Host-only comparison on the labeled public-photo corpus. Uses the production
// difference/registration algorithms with approximate AWT source decoding.
// Compile with SimilarityPhotoCopyBenchmark and SimilarityEmbeddingBenchmark.
import com.marios.swipephotocleaner.core.*;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.util.*;
import kotlin.jvm.functions.Function0;
import kotlin.Unit;
public class SimilarityHeatmapBenchmark {
 // Kotlin internal methods are module-name-mangled (e.g. compare$app in
 // AGP output, compare$main in a standalone core compile).
 private static final java.lang.reflect.Method registration = Arrays.stream(PhotoRegistration.class.getDeclaredMethods())
     .filter(m -> m.getName().startsWith("compare$") && Arrays.equals(m.getParameterTypes(),
         new Class<?>[]{int[].class,int.class,int.class,int[].class,int.class,int.class,Function0.class}))
     .reduce((a,b) -> {throw new IllegalStateException("Ambiguous production registration");})
     .orElseThrow(() -> new IllegalStateException("Production registration signature not found"));
 record Masks(int[] first, boolean fallback){}
 static Masks compare(SimilarityPhotoCopyBenchmark.R a, SimilarityPhotoCopyBenchmark.R b) throws Exception {
  boolean reversed=b.w()*b.h()<a.w()*a.h();
  var first=reversed?b:a; var second=reversed?a:b;
  var direct = Math.abs(((double)first.w()/first.h())/((double)second.w()/second.h())-1)<=.015
      ? PhotoDifference.INSTANCE.compare(first.pixels(),SimilarityPhotoCopyBenchmark.resize(second,first.w(),first.h()).pixels(),first.w(),first.h(),()->Unit.INSTANCE,true)
      : null;
  if(direct!=null){
   int[] mask=reversed?direct.getSecond():direct.getFirst();
   if(reversed){
    int[] projected=new int[a.w()*a.h()];
    for(int y=0;y<a.h();y++)for(int x=0;x<a.w();x++)
     projected[y*a.w()+x]=mask[Math.min(first.h()-1,(int)((y+.5)*first.h()/a.h()))*first.w()+Math.min(first.w()-1,(int)((x+.5)*first.w()/a.w()))];
    mask=projected;
   }
   return new Masks(mask,false);
  }
  var geometry=(PhotoRegistration.Geometry)registration.invoke(PhotoRegistration.INSTANCE,a.pixels(),a.w(),a.h(),b.pixels(),b.w(),b.h(),(Function0<Unit>)()->Unit.INSTANCE);
  return geometry==null?null:new Masks(geometry.getFirst(),true);
 }
 public static void main(String[] args)throws Exception{
  var root=Path.of(args[0]); var scenes=new LinkedHashMap<String,Map<String,SimilarityPhotoCopyBenchmark.R>>();
  var labels=new LinkedHashMap<String,String>();
  for(var line:Files.readAllLines(root.resolve("manifest.tsv"))){var x=line.split("\\t");var id=x[2].substring(0,x[2].length()-x[1].length()-5); var im=ImageIO.read(root.resolve(x[2]).toFile());scenes.computeIfAbsent(id,k->new HashMap<>()).put(x[1],SimilarityPhotoCopyBenchmark.bound(im,384));labels.put(id,x[0]);}
  var counts=new TreeMap<String,int[]>(); var fractions=new TreeMap<String,List<Double>>();long t=System.nanoTime();
  for(var scene:scenes.entrySet()){
   var a=scene.getValue().get("original");
   for(var variant:List.of("jpeg85","small45","brightness","local-edit","shift","rotate4","rotate90","crop")){
    var b=scene.getValue().get(variant); var masks=compare(a,b);
    var countsV=counts.computeIfAbsent(variant,k->new int[4]);countsV[0]++;
    if(masks==null)continue;
    countsV[masks.fallback?2:1]++;
    var mask=masks.first;
    int active=0;for(int p:mask)if((p>>>24)!=0)active++;
    fractions.computeIfAbsent(variant,k->new ArrayList<>()).add((double)active/mask.length);
    if(variant.equals("local-edit")){int i=0,inside=0,outside=0;for(int y=0;y<a.h();y++)for(int x=0;x<a.w();x++){if((mask[i++]>>>24)!=0){if(x>=a.w()*.40&&x<=a.w()*.57&&y>=a.h()*.40&&y<=a.h()*.57)inside++;else outside++;}}if(inside>0&&outside<=inside/2)countsV[3]++;}
   }
  }
  int unrelated=0,accepted=0;
  var keys=new ArrayList<>(scenes.keySet());
  for(int i=0;i<keys.size();i++){
   var a=keys.get(i);var b=keys.get((i+1)%keys.size());
   if(labels.get(a).equals(labels.get(b)))continue;
   unrelated++;
   if(compare(scenes.get(a).get("original"),scenes.get(b).get("original"))!=null){accepted++;System.out.println("UNRELATED_ALIGNMENT "+a+" "+b);}
  }
  counts.forEach((k,v)->{var f=fractions.getOrDefault(k,List.of());System.out.printf(Locale.ROOT,"%s total/direct/fallback/local=%s active_alpha_mean=%.5f max=%.5f%n",k,Arrays.toString(v),f.stream().mapToDouble(Double::doubleValue).average().orElse(0),f.stream().mapToDouble(Double::doubleValue).max().orElse(0));});
  System.out.println("UNRELATED total/accepted="+unrelated+"/"+accepted);
  System.out.println("HEATMAP_HOST_MS="+(System.nanoTime()-t)/1_000_000);
 }
}
