/*
 * SleepCheck.java - how long does Thread.sleep(ms) really take on this machine?
 *
 *     java tools/SleepCheck.java
 *
 * Why this exists: in the load test, GET /products (Thread.sleep(20) inside the DB
 * connection) took ~30 ms, while GET /products/{id} (Thread.sleep(15)) took ~16 ms.
 * Hypothesis: on Windows, HotSpot only raises the system timer to 1 ms resolution
 * while some thread is in a sleep that is NOT a multiple of 10 ms. A sleep of 20,
 * 120, ... ms on its own runs on the default ~15.6 ms timer tick and gets rounded up.
 *
 * Case A measures sleeps alone. Case B repeats them while a background thread keeps
 * doing 15 ms sleeps (as cache misses, carts and orders do in the load test).
 */
import java.util.Arrays;

public class SleepCheck {
    static double[] measure(int ms, int n) throws InterruptedException {
        double[] t = new double[n];
        for (int i = 0; i < n; i++) {
            long t0 = System.nanoTime();
            Thread.sleep(ms);
            t[i] = (System.nanoTime() - t0) / 1e6;
        }
        Arrays.sort(t);
        return t;
    }

    static void report(String label, int ms, double[] t) {
        System.out.printf("%-34s sleep(%3d): min %6.1f  p50 %6.1f  p95 %6.1f  max %6.1f ms%n",
                label, ms, t[0], t[t.length / 2], t[(int) (t.length * 0.95)], t[t.length - 1]);
    }

    public static void main(String[] args) throws Exception {
        int n = 60;
        int[] sleeps = {5, 15, 20, 25, 35, 120};

        System.out.println("A. alone");
        for (int ms : sleeps) report("A. alone", ms, measure(ms, n));

        Thread background = new Thread(() -> {
            try { while (true) Thread.sleep(15); } catch (InterruptedException e) { /* stop */ }
        });
        background.setDaemon(true);
        background.start();
        Thread.sleep(200);

        System.out.println("B. while another thread sleeps 15 ms in a loop");
        for (int ms : sleeps) report("B. with a 15 ms sleeper", ms, measure(ms, n));
        background.interrupt();

        // A request arrives at a random moment between timer ticks, not right after one.
        // Busy-wait a random 0-16 ms before each sleep to start it at a random phase.
        System.out.println("C. starting at a random point between ticks (like a real request)");
        java.util.Random rnd = new java.util.Random(1);
        for (int ms : new int[]{15, 30, 45, 120}) {
            double[] t = new double[200];
            for (int i = 0; i < t.length; i++) {
                long until = System.nanoTime() + (long) (rnd.nextDouble() * 16_000_000);
                while (System.nanoTime() < until) Thread.onSpinWait();
                long t0 = System.nanoTime();
                Thread.sleep(ms);
                t[i] = (System.nanoTime() - t0) / 1e6;
            }
            double mean = Arrays.stream(t).average().orElse(0);
            Arrays.sort(t);
            report("C. random phase", ms, t);
            System.out.printf("%-34s             mean %6.1f ms%n", "", mean);
        }
    }
}
