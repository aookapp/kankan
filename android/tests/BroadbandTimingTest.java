package app.kankantv.player;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Inet6Address;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

/** Offline transport fixtures. No system DNS, socket, or Android clock is used. */
public class BroadbandTimingTest {
    private static final TimeUnit MS=TimeUnit.MILLISECONDS;
    private static long deadline(long budgetMs){return System.nanoTime()+MS.toNanos(budgetMs);}
    private static InetAddress[] ipv4() throws UnknownHostException {
        return new InetAddress[]{InetAddress.getByAddress(new byte[]{1,1,1,1})};
    }
    private static InetAddress[] dual() throws UnknownHostException {
        byte[] ip=new byte[16];ip[0]=0x26;ip[1]=0x06;ip[2]=0x47;ip[15]=1;
        return new InetAddress[]{ipv4()[0],InetAddress.getByAddress(ip)};
    }
    private static final Regional.Area MOBILE=new Regional.Area("41","mobile");

    @Test public void slowSecondStackGetsOnlyTheUnspentGrace() {
        assertEquals(3500L,Broadband.TOTAL_MS);
        // Synthetic timeline: DNS takes 500ms, first answer another 400ms.
        long elapsed=900L;
        long left=MS.toNanos(Broadband.TOTAL_MS-elapsed);
        long grace=TimeUnit.NANOSECONDS.toMillis(Broadband.remaining(left,MOBILE));
        assertEquals(300L,grace);
        assertEquals(1200L,elapsed+grace);
        assertEquals(1300L,1600L-grace);
        assertEquals(MS.toNanos(25),Broadband.remaining(MS.toNanos(25),MOBILE));
        assertEquals(0,Broadband.remaining(-1,MOBILE));
        assertEquals(left,Broadband.remaining(left,new Regional.Area("41","unknown")));
        assertEquals(left,Broadband.remaining(left,null));
    }

    @Test(timeout=10000) public void stalledDnsConsumesTheBudgetWithoutStartingHttp() {
        AtomicInteger reads=new AtomicInteger();
        CountDownLatch hold=new CountDownLatch(1);
        long start=System.nanoTime();
        try{
            assertThrows(SocketTimeoutException.class,()->Broadband.resolve(null,()->{
                hold.await();
                return dual();
            },addresses->{reads.incrementAndGet();return MOBILE;},deadline(150)));
            assertEquals(0,reads.get());
            System.out.println("Region stalled DNS (150ms fixture budget): "+
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms");
        }finally{hold.countDown();}
    }

    @Test(timeout=15000) public void cancelledDnsCannotBlockOrPublishIntoTheNextLookup() throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),done=new CountDownLatch(1);
        AtomicInteger staleReads=new AtomicInteger();
        FutureTask<Regional.Area> previous=new FutureTask<>(()->Broadband.resolve(null,()->{
            entered.countDown();
            try{
                // Model an old platform resolver still blocked after interrupt.
                while(release.getCount()!=0){
                    try{release.await();}catch(InterruptedException ignored){}
                }
                return dual();
            }finally{done.countDown();}
        },addresses->{staleReads.incrementAndGet();return MOBILE;},deadline(10000)));
        Thread owner=new Thread(previous,"TestLookupOwner");
        owner.setDaemon(true);
        owner.start();
        try{
            assertTrue(entered.await(4,TimeUnit.SECONDS));
            owner.interrupt();
            ExecutionException cause=assertThrows(ExecutionException.class,()->previous.get(4,TimeUnit.SECONDS));
            assertTrue(cause.getCause() instanceof InterruptedException);
            assertSame(MOBILE,Broadband.resolve(null,BroadbandTimingTest::ipv4,
                    addresses->MOBILE,deadline(Broadband.TOTAL_MS)));
            assertEquals(1,done.getCount());
        }finally{release.countDown();}
        assertTrue(done.await(3,TimeUnit.SECONDS));
        assertEquals(0,staleReads.get());
    }

    @Test(timeout=10000) public void bothFamiliesStartAndTheStragglerIsCancelled() throws Exception {
        CountDownLatch started=new CountDownLatch(1),cancelled=new CountDownLatch(1),never=new CountDownLatch(1);
        long start=System.nanoTime();
        try{
            Regional.Area area=Broadband.resolve(null,BroadbandTimingTest::dual,addresses->{
                if(addresses.get(0) instanceof Inet6Address){
                    started.countDown();
                    try{never.await();}catch(InterruptedException interrupt){cancelled.countDown();throw interrupt;}
                    return null;
                }
                if(!started.await(3,TimeUnit.SECONDS))throw new IOException("Families did not race");
                return MOBILE;
            },deadline(Broadband.TOTAL_MS));
            long ms=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            assertSame(MOBILE,area);
            assertTrue(cancelled.await(3,TimeUnit.SECONDS));
            System.out.println("Region dual stack (one stalled, previous grace 1600 ms): "+ms+" ms");
        }finally{never.countDown();}
    }

    @Test public void disagreementStaysUnknownAndSingleUnknownDoesNotGuessAnOperator() throws Exception {
        Regional.Area uncertain=new Regional.Area("41","unknown");
        assertSame(uncertain,Broadband.resolve(null,BroadbandTimingTest::ipv4,
                addresses->uncertain,deadline(Broadband.TOTAL_MS)));
        Regional.Area conflict=Broadband.resolve(null,BroadbandTimingTest::dual,addresses->
                addresses.get(0) instanceof Inet6Address?new Regional.Area("32","mobile"):MOBILE,
                deadline(Broadband.TOTAL_MS));
        assertEquals("00.unknown",conflict.key());
        assertSame(MOBILE,Broadband.resolve(null,BroadbandTimingTest::dual,addresses->{
            if(addresses.get(0) instanceof Inet6Address)throw new IOException("IPv6 unavailable");
            return MOBILE;
        },deadline(Broadband.TOTAL_MS)));
    }
}
