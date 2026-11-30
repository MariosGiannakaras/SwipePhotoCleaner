// Standalone host diagnostic: generated labeled media, real file IO and JPEG
// decoding. No private media, Android assertions, or model-accuracy claims.
import com.marios.swipephotocleaner.core.PhotoSimilarity;
import com.marios.swipephotocleaner.core.PhotoDifference;
import com.marios.swipephotocleaner.core.VisualFingerprint;

import javax.imageio.*;
import javax.imageio.stream.ImageOutputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.List;

public final class SimilarityImageBenchmark {
    record Sample(String label, String variant, boolean screenshot, Path file, VisualFingerprint fp, VisualFingerprint center, byte[] sha, int[] localPixels, int[] coarsePixels, int maxSide) {}
    static BufferedImage scene(int seed) {
        var r = new Random(seed * 10973L + 21);
        var im = new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB);
        var g = im.createGraphics();
        g.setPaint(new GradientPaint(0, 0, new Color(r.nextInt(0xffffff)), 320, 240, new Color(r.nextInt(0xffffff))));
        g.fillRect(0, 0, 320, 240);
        for (int i = 0; i < 20; i++) {
            g.setColor(new Color(r.nextInt(0xffffff)));
            int x = r.nextInt(320), y = r.nextInt(240), w = 20 + r.nextInt(100), h = 20 + r.nextInt(90);
            if ((i & 1) == 0) g.fillOval(x, y, w, h); else g.fillRect(x, y, w, h);
        }
        g.dispose(); return im;
    }
    static BufferedImage resize(BufferedImage in, int w, int h) {
        var out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(in, 0, 0, w, h, null); g.dispose(); return out;
    }
    static void jpg(BufferedImage image, Path file, float q) throws Exception {
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(file.toFile())) {
            writer.setOutput(out);
            var p = writer.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(q);
            writer.write(null, new IIOImage(image, null, null), p);
        } finally { writer.dispose(); }
    }
    static Sample read(String label, String variant, boolean screenshot, Path file) throws Exception {
        byte[] bytes = Files.readAllBytes(file);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) throw new IOException("Could not decode " + file);
        var small = resize(image, 32, 32);
        int x = image.getWidth() * 9 / 100, y = image.getHeight() * 9 / 100;
        var center = resize(image.getSubimage(x,y,image.getWidth()-2*x,image.getHeight()-2*y),32,32);
        var centered = PhotoSimilarity.INSTANCE.fingerprint(center.getRGB(0,0,32,32,null,0,32),image.getWidth(),image.getHeight());
        return new Sample(label,variant,screenshot,file,PhotoSimilarity.INSTANCE.fingerprint(
            small.getRGB(0,0,32,32,null,0,32), image.getWidth(), image.getHeight()),
            centered, MessageDigest.getInstance("SHA-256").digest(bytes),
            resize(image,224,168).getRGB(0,0,224,168,null,0,224),
            resize(image,96,72).getRGB(0,0,96,72,null,0,96),
            Math.max(image.getWidth(),image.getHeight()));
    }
    static void accuracy(Path dir) throws Exception {
        var samples = new ArrayList<Sample>();
        for (int i = 0; i < 12; i++) {
            String label = "scene-" + i;
            var im = scene(i);
            if (i >= 10) {
                var g = im.createGraphics(); g.setColor(i == 10 ? new Color(110,110,110) : new Color(112,112,112));
                g.fillRect(0,0,320,240); g.dispose();
            }
            if (i == 8 || i == 9) {
                var g = im.createGraphics(); g.setColor(Color.WHITE); g.fillRect(0,0,320,35);
                g.setColor(Color.BLACK); g.drawString("Synthetic screen " + i,8,20); g.dispose();
            }
            boolean screenshot = i == 8 || i == 9;
            Path original = dir.resolve(label + ".jpg");
            jpg(im, original, .92f);
            samples.add(read(label,"original",screenshot,original));
            Path copy = dir.resolve(label + "-copy.jpg"); Files.copy(original,copy);
            samples.add(read(label,"exact",screenshot,copy));
            Path recompressed = dir.resolve(label + "-recompressed.jpg");
            jpg(resize(ImageIO.read(original.toFile()),160,120),recompressed,.45f);
            samples.add(read(label,"recompressed",screenshot,recompressed));
            Path cropped = dir.resolve(label + "-cropped.jpg");
            jpg(im.getSubimage(28,21,264,198),cropped,.85f);
            samples.add(read(label,"crop",screenshot,cropped));
            Path edited = dir.resolve(label + "-edited.jpg");
            var edit = resize(im,320,240); var g = edit.createGraphics();
            g.setColor(new Color(255,200,100,45)); g.fillRect(0,0,320,240); g.dispose();
            jpg(edit,edited,.85f); samples.add(read(label,"color-edit",screenshot,edited));
            Path burst = dir.resolve(label + "-burst.jpg");
            var shifted = new BufferedImage(320,240,BufferedImage.TYPE_INT_RGB); g=shifted.createGraphics();
            g.drawImage(im,4,3,null); g.dispose(); jpg(shifted,burst,.85f);
            samples.add(read(label,"burst-shift",screenshot,burst));
        }
        long tp=0,fp=0,fn=0,gateTp=0,gateFp=0,gateFn=0,alternativeTP=0,alternativeFP=0,alternativeFN=0,exact=0;
        Map<String,int[]> variants = new TreeMap<>();
        long strictOldTP=0,strictOldFP=0,strictOldFN=0,strictNewTP=0,strictNewFP=0,strictNewFN=0;
        long verificationPairs=0, verificationNanos=0;
        var unchangedVariants=Set.of("original","exact","recompressed");
        for (int i=0;i<samples.size();i++) for (int j=i+1;j<samples.size();j++) {
            var a=samples.get(i); var b=samples.get(j);
            boolean same=a.label.equals(b.label), byteSame=Arrays.equals(a.sha,b.sha);
            if(byteSame) { if (!same) throw new AssertionError("Cross-label identical bytes"); exact++; }
            boolean visual=byteSame||PhotoSimilarity.INSTANCE.visualMatch(a.fp,b.fp,a.screenshot||b.screenshot);
            boolean gate=visual||(!a.screenshot&&!b.screenshot&&PhotoSimilarity.INSTANCE.similarCandidate(a.fp,b.fp,1000L,1500L));
            boolean alternative=gate || (!a.screenshot && !b.screenshot &&
                PhotoSimilarity.INSTANCE.centerCropCandidate(a.fp,b.fp,
                    a.center.getTextured()?a.center.getHash():null,b.center.getTextured()?b.center.getHash():null));
            // Strict visual-copy truth differs from the broad same-scene
            // candidate truth: edited/cropped/shifted photos are not copies.
            boolean strictTruth=same && unchangedVariants.contains(a.variant) && unchangedVariants.contains(b.variant);
            boolean verified=byteSame;
            if(!byteSame && visual && !a.screenshot && !b.screenshot) {
                long start=System.nanoTime();
                var diff=PhotoDifference.INSTANCE.compare(a.localPixels,b.localPixels,224,168,
                    () -> kotlin.Unit.INSTANCE,false);
                verificationNanos+=System.nanoTime()-start;verificationPairs++;
                verified=diff!=null && diff.getVisuallyEquivalent();
                if(!verified && (double)Math.max(a.maxSide,b.maxSide)/Math.min(a.maxSide,b.maxSide)>=1.25) {
                    var coarse=PhotoDifference.INSTANCE.compare(a.coarsePixels,b.coarsePixels,96,72,
                        () -> kotlin.Unit.INSTANCE,false);
                    verified=coarse!=null && coarse.getResizedCopyEquivalent();
                }
            }
            if(strictTruth){if(visual)strictOldTP++;else strictOldFN++;if(verified)strictNewTP++;else strictNewFN++;}
            else{if(visual)strictOldFP++;if(verified)strictNewFP++;}
            if(same) {if(visual)tp++;else fn++;if(gate)gateTp++;else gateFn++;if(alternative)alternativeTP++;else alternativeFN++;}
            else {if(visual)fp++;if(gate)gateFp++;if(alternative)alternativeFP++;}
            if(same && a.variant.equals("original")) {
                var v=variants.computeIfAbsent(b.variant,k->new int[4]);v[0]++;if(visual)v[1]++;if(gate)v[2]++;if(alternative)v[3]++;
            }
        }
        System.out.printf("LABELED_GENERATED samples=%d exactPairs=%d visualTP=%d visualFP=%d visualFN=%d candidateTP=%d candidateFP=%d candidateFN=%d%n",
            samples.size(),exact,tp,fp,fn,gateTp,gateFp,gateFn);
        System.out.printf("PROPOSED_CENTER_CROP candidateTP=%d candidateFP=%d candidateFN=%d%n",alternativeTP,alternativeFP,alternativeFN);
        System.out.printf("STRICT_VISUAL_COPY previousTP=%d previousFP=%d previousFN=%d verifiedTP=%d verifiedFP=%d verifiedFN=%d pairs=%d ms=%.2f%n",
            strictOldTP,strictOldFP,strictOldFN,strictNewTP,strictNewFP,strictNewFN,verificationPairs,verificationNanos/1e6);
        variants.forEach((k,v)->System.out.printf("VARIANT %s count=%d visual=%d candidate=%d proposed=%d%n",k,v[0],v[1],v[2],v[3]));
    }
    static void scale(Path dir, int count) throws Exception {
        long start=System.nanoTime(), bytes=0, expected=0;
        var r = new Random(11);
        for (int i=0;i<count;i++) {
            // Independent encoded files with varied color, shapes, dimensions.
            var image = resize(scene(r.nextInt(100000)),128,96);
            Path file=dir.resolve("scale-"+i+".jpg");
            jpg(image,file,.75f);
            bytes+=Files.size(file);
        }
        long created=System.nanoTime();
        for(int pass=0;pass<2;pass++) {
            long t=System.nanoTime(), checksum=0;
            for(int i=0;i<count;i++) {
                var item=read("scale", "file", false, dir.resolve("scale-"+i+".jpg"));
                checksum=Long.rotateLeft(checksum,7)^item.fp.getHash();
            }
            if(pass==0)expected=checksum;
            else if(checksum!=expected)throw new AssertionError("First/repeat file fingerprints diverged");
            System.out.printf("FILE_DECODE pass=%d count=%d bytes=%d ms=%d checksum=%016x%n",pass+1,count,bytes,(System.nanoTime()-t)/1_000_000,checksum);
        }
        System.out.printf("FILE_GENERATE count=%d ms=%d stableChecksum=%016x%n",count,(created-start)/1_000_000,expected);
    }
    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("spc-similarity-host-");
        try { accuracy(dir); int count=args.length>0?Integer.parseInt(args[0]):10000; if(count>0) scale(dir,count); }
        finally { try(var files=Files.walk(dir)){for(Path file:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);} }
    }
}
