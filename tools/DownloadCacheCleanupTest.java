import dev.saltupdater.core.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class DownloadCacheCleanupTest {
    public static void main(String[] args) throws Exception {
        Path root=Path.of("build/cleanup-test").toAbsolutePath().normalize();
        delete(root);
        Path downloads=root.resolve("downloads"); Files.createDirectories(downloads);
        Path old=module(downloads,"old.spmod","dev.test","1.0.0");
        Path newer=module(downloads,"newer.spmod","dev.test","3.0.0");
        Path unknown=module(downloads,"unknown.spmod","dev.other","9.0.0");
        Path invalid=downloads.resolve("invalid.spmod"); Files.writeString(invalid,"bad");
        ModInfo info=new ModInfo("dev.test","Test","2.0.0","T","", "", "test",null,null,true,false);
        List<DownloadCacheCleanup.Candidate> found=DownloadCacheCleanup.find(downloads,List.of(new ModRow(info)));
        if(found.size()!=2) throw new AssertionError("candidates="+found.size());
        Path foundOld=found.stream().filter(c->c.file().equals(old)).findFirst().orElseThrow().file();
        Path foundUnknown=found.stream().filter(c->c.file().equals(unknown)).findFirst().orElseThrow().file();
        if(!DownloadCacheCleanup.delete(downloads,new DownloadCacheCleanup.Candidate(foundOld,"dev.test","1.0.0",true))) throw new AssertionError("delete old failed");
        if(!DownloadCacheCleanup.delete(downloads,new DownloadCacheCleanup.Candidate(foundUnknown,"dev.other","9.0.0",false))) throw new AssertionError("delete unknown failed");
        if(Files.exists(old)||Files.exists(unknown)) throw new AssertionError("candidate not deleted");
        if(!Files.exists(newer)||!Files.exists(invalid)) throw new AssertionError("kept file deleted");
        Path outside=root.resolve("outside.spmod"); Files.writeString(outside,"x");
        DownloadCacheCleanup.Candidate evil=new DownloadCacheCleanup.Candidate(outside,"dev.test","1.0.0",true);
        if(DownloadCacheCleanup.delete(downloads,evil)) throw new AssertionError("outside deleted");
        System.out.println("CLEANUP_SCAN_OK candidates="+found.size()+" old_deleted=true unknown_deleted=true newer_kept=true invalid_kept=true outside_blocked=true");
    }
    static Path module(Path dir,String name,String id,String version) throws Exception {
        Path file=dir.resolve(name);
        try(ZipOutputStream z=new ZipOutputStream(Files.newOutputStream(file))){
            z.putNextEntry(new ZipEntry("classes/META-INF/MANIFEST.MF"));
            String m="Manifest-Version: 1.0\r\nPlugin-Id: "+id+"\r\nPlugin-Version: "+version+"\r\nPlugin-Name: Test\r\n\r\n";
            z.write(m.getBytes(java.nio.charset.StandardCharsets.UTF_8)); z.closeEntry();
            z.putNextEntry(new ZipEntry("classes/Test.class")); z.write(new byte[]{1}); z.closeEntry();
        }
        return file;
    }
    static void delete(Path p)throws Exception{if(!Files.exists(p))return;try(var s=Files.walk(p)){for(Path x:s.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(x);}}
}
