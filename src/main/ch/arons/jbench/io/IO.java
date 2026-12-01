package ch.arons.jbench.io;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.DecimalFormat;
import java.util.Random;

import ch.arons.jbench.Config;
import ch.arons.jbench.Print;

/**
 * Performs write/read io test.
 */
public class IO {

    static final DecimalFormat DF = new DecimalFormat("###.##");
    
    private static void printHelp() {
        System.err.println("jbench io");
        System.err.println("options:");
        System.err.println(" block_size=8 (kb)");
        System.err.println(" numOfBlocks=262144");
        System.err.println(" drop_caches=false (Linux/WSL: sync and clear system caches before write/read; requires root)");
    }

    /**
     * Main method.
     */
    public static void main(String[] args) {

        int blockSizeKb = 8;
        long numBlocks = 256 * 1024;
        boolean dropCaches = false;
        
        for (int i = 0; i < args.length; i++) {
            if ( "-h".equals(args[i]) || "--help".equals(args[i]) ) {
                printHelp();
                System.exit(0);
            }
            
            if ( args[i].startsWith("block_size=") ) {
                blockSizeKb = Integer.parseInt( args[i].replace("block_size=", "") );
            } 
            
            if ( args[i].startsWith("numOfBlocks=") ) {
                numBlocks = Integer.parseInt(  args[i].replace("numOfBlocks=", "") );
            }
            if (args[i].startsWith("drop_caches=")) {
                String value = args[i].substring("drop_caches=".length());
                if (!"true".equals(value) && !"false".equals(value)) {
                    throw new IllegalArgumentException("drop_caches must be true or false");
                }
                dropCaches = Boolean.parseBoolean(value);
            }
            
        }
        
        if (blockSizeKb <= 0 || numBlocks <= 0
                || blockSizeKb > Integer.MAX_VALUE / Config.KILOBYTE
                || numBlocks > (2L * 1024 * Config.MEGABYTE) / (blockSizeKb * (long) Config.KILOBYTE)) {
            throw new IllegalArgumentException("Block size and count must be positive; file cannot be bigger than 2GB");
        }
        if (dropCaches) {
            checkCacheControl();
        }
        
        Print.logTime();
        Print.logCurrentSystem();
        
        System.out.println("Start IO test");
        System.out.println(" block_size=" + blockSizeKb + " (kb)");
        System.out.println(" numOfBlocks=" + numBlocks);
        System.out.println(" drop_caches=" + dropCaches);
        System.out.println(dropCaches
                ? "Linux cache-drop mode: write timing includes fsync; cache clearing is outside timings."
                : "Buffered mode: results can include OS caching; writes are not forced to storage.");
        if (dropCaches) {
            System.out.println("Only Linux caches are cleared, including on WSL; Windows host and device caches may remain warm.");
        }
        
        System.out.println(" fileSize=" + ( (numBlocks * blockSizeKb * Config.KILOBYTE) / Config.MEGABYTE ) + " mb" );
        
        File localDir = new File("./");

        System.out.println("Location: " + localDir.getAbsolutePath());
        System.out.println("Total size : " + localDir.getTotalSpace() / Config.MEGABYTE + " mb");
        System.out.println("Usable : " + localDir.getUsableSpace() / Config.MEGABYTE + " mb");
        System.out.println("Free : " + localDir.getFreeSpace() / Config.MEGABYTE + " mb");

        try {
            File testFile = Files.createTempFile(localDir.toPath(), "jbench-", ".tmp").toFile();
            try {
                if (dropCaches) {
                    clearLinuxCaches();
                }
                writeTest(blockSizeKb, numBlocks, testFile, dropCaches);
                if (dropCaches) {
                    clearLinuxCaches();
                }
                readTest(blockSizeKb, numBlocks, testFile);
            } finally {
                Files.deleteIfExists(testFile.toPath());
            }
        } catch (IOException ex) {
            throw new IllegalStateException("IO benchmark failed: " + ex.getMessage(), ex);
        }
        
    }



    private static void checkCacheControl() {
        if (!"Linux".equalsIgnoreCase(System.getProperty("os.name"))) {
            throw new IllegalStateException("drop_caches=true requires Linux (run the Linux JVM/binary inside WSL)");
        }
        if (!Files.isWritable(Path.of("/proc/sys/vm/drop_caches"))) {
            throw new IllegalStateException("Cannot write /proc/sys/vm/drop_caches. Run with sudo/root on Linux or WSL; procfs must be writable.");
        }
    }

    private static void clearLinuxCaches() throws IOException {
        System.out.println("Syncing writes and clearing Linux page, dentry and inode caches (system-wide)...");
        Process sync = new ProcessBuilder("sync").inheritIO().start();
        try {
            if (sync.waitFor() != 0) {
                throw new IOException("sync failed; refusing to report a cache-cleared result");
            }
        } catch (InterruptedException ex) {
            sync.destroy();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while syncing writes", ex);
        }
        Files.writeString(Path.of("/proc/sys/vm/drop_caches"), "3\n", StandardOpenOption.WRITE);
    }

    private static void writeTest(int blockSizeKb, long numBlocks, File testFile, boolean syncWrites) {
        System.out.println("+++ writing test");

        //prepare data
        Random rd = new Random();
        int blockSize = blockSizeKb * Config.KILOBYTE;
        byte[] blockArr = new byte[blockSize];
        for (int b = 0; b < blockArr.length; b++) {
            if (b % 2 == 0) {
                blockArr[b] = (byte) rd.nextInt();
            }
        }

        long totalBytesWritten = 0;

        long startTime = System.nanoTime();
        try (RandomAccessFile raf = new RandomAccessFile(testFile, "rw")) {
            for (long b = 0; b < numBlocks; b++) {
                raf.seek(b * blockSize);
                raf.write(blockArr, 0, blockSize);
                totalBytesWritten += blockSize;
            }
            if (syncWrites) {
                raf.getFD().sync();
            }
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        } 
        long endTime = System.nanoTime();

        long elapsedTimeNs = endTime - startTime;
        double sec = elapsedTimeNs / (double) 1000000000;
        double mbWritten = totalBytesWritten / (double) Config.MEGABYTE;
        double bwMbSec = mbWritten / sec;
        System.out.println("write IO is " + bwMbSec + " MB/s");
        System.out.println(DF.format(mbWritten) + "MB written in " + DF.format(sec) + " sec");
    }
    
    
    private static void readTest(int blockSizeKb, long numBlocks, File testFile) {
        System.out.println("+++  reading test");
        int blockSize = blockSizeKb * Config.KILOBYTE;
        byte[] blockArr = new byte[blockSize];
        
        long totalBytesRead = 0;
        long startTime = System.nanoTime();
        try (RandomAccessFile raf = new RandomAccessFile(testFile, "r")) {

            for (int b = 0; b < numBlocks; b++) {
                raf.seek(b * blockSize);
                raf.readFully(blockArr, 0, blockSize);
                totalBytesRead += blockSize;
            }
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        } 
        long endTime = System.nanoTime();

        long elapsedTimeNs = endTime - startTime;
        double sec = elapsedTimeNs / (double) 1000000000;
        double mbRead = totalBytesRead / (double) Config.MEGABYTE;
        double bwMbSec = mbRead / sec;
        System.out.println("read IO is " + bwMbSec + " MB/s");
        System.out.println(DF.format(mbRead) + "MB read in " + DF.format(sec) + " sec");
    }

}
