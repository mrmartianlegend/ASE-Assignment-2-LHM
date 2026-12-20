import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;

/** LH Medical Company. UC-01. All records and tariffs are fictional. */
public final class Lhm {
    enum Channel { ONLINE, WALK_IN }
    enum Status { DRAFT, ESTIMATED, CONFIRMED, DECLINED }
    record Patient(String id) {}
    record Practitioner(String id) {}
    record Appointment(String id, Patient patient, Channel channel,
                       LocalDate opened) {}
    record Receipt(String appointmentId, String courseId) {}

    static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    record HistoryEntry(String category, LocalDate date, String note,
                        List<String> flags) {
        HistoryEntry { flags = List.copyOf(flags); }
    }

    record MedicalHistory(String patientId, LocalDate asOf,
                          List<HistoryEntry> entries) {
        MedicalHistory { entries = List.copyOf(entries); }

        Set<String> flags() {
            var result = new TreeSet<String>();
            for (var e : entries) result.addAll(e.flags());
            return Collections.unmodifiableSet(result);
        }
    }

    interface HistoryStore {
        MedicalHistory read(String patientId);
    }

    interface HistoryOutput {
        void output(String text);
    }

    abstract static class MedicalHistoryReport {
        private final HistoryOutput destination;

        MedicalHistoryReport(HistoryOutput destination) {
            this.destination = destination;
        }

        final void print(MedicalHistory h) { destination.output(format(h)); }
        abstract String format(MedicalHistory h);
    }

    static final class FullHistoryReport extends MedicalHistoryReport {
        FullHistoryReport(HistoryOutput out) { super(out); }

        @Override String format(MedicalHistory h) {
            var text = new StringBuilder("History for " + h.patientId());
            var ordered = h.entries().stream()
                .sorted(Comparator.comparing(HistoryEntry::category)
                    .thenComparing(HistoryEntry::date)).toList();
            String last = "";
            for (var e : ordered) {
                String key = e.category() + " / " + YearMonth.from(e.date());
                if (!key.equals(last)) text.append("\n").append(key);
                last = key;
                text.append("\n  ").append(e.date()).append(" ")
                    .append(e.note()).append(" ").append(e.flags());
            }
            if (ordered.isEmpty()) text.append("\nNo entries returned.");
            return text + "\nRecorded flags: " + (h.flags().isEmpty()
                ? "none listed, allergy status unknown" : h.flags());
        }
    }

    // A fee is an integer number of pence. Plans can repeat a line.
    sealed interface TreatmentItem permits Consultation, Vaccination {
        int fee();
    }

    record Consultation(int blocks) implements TreatmentItem {
        Consultation { require(blocks >= 1 && blocks <= 8, "blocks"); }
        public int fee() { return 2000 * blocks; }
    }

    record Vaccination(int product) implements TreatmentItem {
        Vaccination { require(product >= 0 && product <= 99900, "product"); }
        public int fee() { return product + 500; }
    }

    static final class TreatmentCourse {
        private final Appointment appointment;
        private final Practitioner contact;
        private Status status = Status.DRAFT;
        private MedicalHistory reviewed;
        private List<TreatmentItem> items = List.of();
        private LocalDate plannedEnd;
        private Long total;

        TreatmentCourse(Appointment a, Practitioner p) {
            appointment = Objects.requireNonNull(a);
            contact = Objects.requireNonNull(p);
        }

        void checkDraft() { require(status == Status.DRAFT, "draft only"); }

        void review(HistoryStore store, FullHistoryReport report,
                    Predicate<MedicalHistory> acknowledge) {
            checkDraft();
            require(reviewed == null, "already reviewed");
            String id = appointment.patient().id();
            var h = store.read(id);
            require(h != null, "unavailable");
            require(id.equals(h.patientId()), "wrong record");
            require(appointment.opened().equals(h.asOf()), "stale");
            report.print(h);
            require(acknowledge.test(h), "unacknowledged");
            reviewed = h;
        }

        long estimateCost(List<TreatmentItem> plan, LocalDate end) {
            checkDraft();
            require(reviewed != null, "review required");
            require(plan != null && !plan.isEmpty(), "empty plan");
            require(end != null && !end.isBefore(appointment.opened()), "date");
            var copy = new ArrayList<>(plan);
            require(!copy.contains(null), "missing item");
            var saved = List.copyOf(copy);
            long sum = saved.stream().mapToLong(TreatmentItem::fee).sum();
            items = saved;
            plannedEnd = end;
            total = sum;
            status = Status.ESTIMATED;
            return sum;
        }

        Status recordDecision(boolean yes) {
            require(status == Status.ESTIMATED, "estimate required");
            status = yes ? Status.CONFIRMED : Status.DECLINED;
            return status;
        }
    }

    // One instance models one booking session with one slot per contact.
    static final class LHMSystem {
        private final Set<Patient> patients;
        private final Set<Practitioner> free;
        private final HistoryStore store;
        private final FullHistoryReport report;
        private final LocalDate day;
        private final Map<String, Appointment> appointments = new HashMap<>();
        private final Map<String, TreatmentCourse> courses = new HashMap<>();

        LHMSystem(Set<Patient> patients, List<Practitioner> staff,
                  HistoryStore store, HistoryOutput out, LocalDate day) {
            this.patients = Set.copyOf(patients);
            free = new LinkedHashSet<>(List.copyOf(staff));
            this.store = Objects.requireNonNull(store);
            report = new FullHistoryReport(out);
            this.day = Objects.requireNonNull(day);
        }

        public synchronized Receipt requestAppointment(String id, Channel ch) {
            var patient = new Patient(id);
            require(patients.contains(patient) && ch != null, "request");
            int n = appointments.size() + 1;
            var a = new Appointment("A" + n, patient, ch, day);
            appointments.put(a.id(), a);
            if (free.isEmpty()) return new Receipt(a.id(), null);
            var p = free.iterator().next();
            free.remove(p);
            courses.put("C" + n, new TreatmentCourse(a, p));
            return new Receipt(a.id(), "C" + n);
        }

        private synchronized TreatmentCourse course(String id) {
            var c = courses.get(id);
            require(c != null, "unknown course");
            return c;
        }

        public Set<String> reviewHistory(String id,
                                         Predicate<MedicalHistory> ack) {
            var c = course(id);
            synchronized (c) {
                c.review(store, report, ack);
                return c.reviewed.flags();
            }
        }

        public long estimateCost(String id, List<TreatmentItem> plan,
                                 LocalDate end) {
            var c = course(id);
            synchronized (c) { return c.estimateCost(plan, end); }
        }

        public Status recordCostDecision(String id, boolean yes) {
            var c = course(id);
            synchronized (c) { return c.recordDecision(yes); }
        }
    }

    // Fixed session date and three synthetic entries for repeatable runs.
    static final LocalDate DAY = LocalDate.of(2026, 11, 20);
    static final MedicalHistory SAMPLE = new MedicalHistory("P01", DAY, List.of(
        new HistoryEntry("Vaccination", LocalDate.of(2026, 4, 2),
                         "Visit C", List.of("Flag A")),
        new HistoryEntry("Consultation", LocalDate.of(2026, 1, 22),
                         "Visit B", List.of("Flag B")),
        new HistoryEntry("Consultation", LocalDate.of(2026, 1, 3),
                         "Visit A", List.of("Flag A"))));
    static final MedicalHistory EMPTY =
        new MedicalHistory("P02", DAY, List.of());
    static final List<TreatmentItem> PLAN =
        List.of(new Consultation(2), new Vaccination(2000));

    static LHMSystem session(HistoryStore store, HistoryOutput output) {
        return new LHMSystem(Set.of(new Patient("P01"), new Patient("P02")),
            List.of(new Practitioner("D07")), store, output, DAY);
    }

    static MedicalHistory lookup(String id) {
        return switch (id) {
            case "P01" -> SAMPLE;
            case "P02" -> EMPTY;
            default -> null;
        };
    }

    static String ask(Scanner in, String prompt) {
        System.out.println(prompt);
        require(in.hasNextLine(), "input ended");
        return in.nextLine().trim().toUpperCase(Locale.ROOT);
    }

    static boolean answer(Scanner in, String question) {
        String s = ask(in, question + " [Y/N]");
        require(s.equals("Y") || s.equals("N"), "enter Y or N");
        return s.equals("Y");
    }

    static void run(boolean live) {
        var in = new Scanner(System.in);
        var app = session(Lhm::lookup, System.out::println);
        String id = live ? ask(in, "Patient [P01/P02]") : "P01";
        Channel ch = live ? Channel.valueOf(ask(in, "Channel [ONLINE/WALK_IN]"))
                          : Channel.ONLINE;
        Receipt r = app.requestAppointment(id, ch);
        String ref = r.courseId();
        System.out.println(ch + " " + r.appointmentId() + " " +
            (ref == null ? "PENDING" : ref + " DRAFT"));
        if (ref == null) return;
        app.reviewHistory(ref, h -> !live || answer(in, "Review completed?"));
        List<TreatmentItem> plan = PLAN;
        LocalDate end = DAY.plusDays(7);
        if (live) {
            int blocks = Integer.parseInt(ask(in, "15 minute blocks [1-8]"));
            plan = new ArrayList<>();
            plan.add(new Consultation(blocks));
            if (answer(in, "Add vaccination?")) plan.add(new Vaccination(2000));
            end = LocalDate.parse(ask(in, "End YYYY-MM-DD from " + DAY));
        }
        long price = app.estimateCost(ref, plan, end);
        System.out.println(ref + " ESTIMATED GBP " +
            BigDecimal.valueOf(price, 2) + " ending " + end);
        boolean yes = !live || answer(in, "Patient accepts estimate?");
        System.out.println(ref + " " + app.recordCostDecision(ref, yes));
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length == 0 ? "demo" : args[0];
        if (mode.equals("test")) { Tests.runAll(); return; }
        try {
            require(mode.equals("run") || mode.equals("demo"), "run/demo/test");
            run(mode.equals("run"));
        } catch (IllegalArgumentException | IllegalStateException |
                 java.time.DateTimeException ex) {
            System.err.println("Stopped: " + ex.getMessage());
            System.exit(1);
        }
    }

    static final class Tests {
        static int passed;

        static void eq(Object expected, Object actual) {
            if (!Objects.equals(expected, actual))
                throw new AssertionError("expected " + expected + " got " + actual);
        }

        static void reject(String message, Runnable action) {
            try { action.run(); }
            catch (IllegalStateException e) { eq(message, e.getMessage()); return; }
            throw new AssertionError("missing rejection " + message);
        }

        static void test(String name, Runnable action) {
            System.out.println("RUN " + name);
            action.run();
            passed++;
        }

        static TreatmentCourse draft() {
            var a = new Appointment("A1", new Patient("P01"), Channel.ONLINE, DAY);
            return new TreatmentCourse(a, new Practitioner("D07"));
        }

        static TreatmentCourse ready() {
            var c = draft();
            c.review(Lhm::lookup, new FullHistoryReport(t -> {}), h -> true);
            return c;
        }

        static void unpriced(TreatmentCourse c) {
            eq(Status.DRAFT, c.status);
            eq(null, c.total);
            eq(null, c.plannedEnd);
            eq(List.of(), c.items);
        }

        static LHMSystem booked(HistoryStore source, HistoryOutput out) {
            var app = session(source, out);
            eq(new Receipt("A1", "C1"),
               app.requestAppointment("P01", Channel.ONLINE));
            return app;
        }

        static void badSource(MedicalHistory h, String why) {
            var app = booked(id -> h, t -> { throw new AssertionError(t); });
            reject(why, () -> app.reviewHistory("C1", x -> true));
            eq(null, app.course("C1").reviewed);
            unpriced(app.course("C1"));
        }

        static void prices() {
            test("T01 consultation bounds", () -> {
                eq(2000, new Consultation(1).fee());
                eq(16000, new Consultation(8).fee());
                reject("blocks", () -> new Consultation(0));
                reject("blocks", () -> new Consultation(9));
            });
            test("T02 vaccination bounds", () -> {
                eq(500, new Vaccination(0).fee());
                eq(100400, new Vaccination(99900).fee());
                reject("product", () -> new Vaccination(-1));
                reject("product", () -> new Vaccination(99901));
            });
            test("T03 no review", () -> {
                var c = draft();
                reject("review required", () -> c.estimateCost(PLAN, DAY));
                unpriced(c);
            });
            test("T04 missing items", () -> {
                var c = ready();
                reject("empty plan", () -> c.estimateCost(List.of(), DAY));
                reject("empty plan", () -> c.estimateCost(null, DAY));
                reject("missing item", () ->
                    c.estimateCost(Arrays.asList(
                        new Consultation(2), null), DAY.plusDays(1)));
                unpriced(c);
            });
            test("T05 end date boundary", () -> {
                var c = ready();
                reject("date", () -> c.estimateCost(PLAN, DAY.minusDays(1)));
                reject("date", () -> c.estimateCost(PLAN, null));
                unpriced(c);
                eq(6500L, c.estimateCost(PLAN, DAY));
                eq(DAY, c.plannedEnd);
            });
            test("T06 repeated charges and immutable plan", () -> {
                var lines = new ArrayList<TreatmentItem>();
                lines.add(new Vaccination(3));
                lines.add(new Vaccination(3));
                var c = ready();
                eq(1006L, c.estimateCost(lines, DAY));
                lines.clear();
                eq(2, c.items.size());
                eq(1006L, c.total);
            });
            test("T07 premature decision", () -> {
                var c = ready();
                reject("estimate required", () -> c.recordDecision(true));
                unpriced(c);
            });
            test("T08 reversal after acceptance", () -> {
                var c = ready();
                c.estimateCost(PLAN, DAY);
                eq(Status.CONFIRMED, c.recordDecision(true));
                reject("estimate required", () -> c.recordDecision(false));
                eq(Status.CONFIRMED, c.status);
                eq(6500L, c.total);
                eq(PLAN, c.items);
            });
            test("T09 replay after refusal", () -> {
                var c = ready();
                c.estimateCost(PLAN, DAY);
                eq(Status.DECLINED, c.recordDecision(false));
                reject("estimate required", () -> c.recordDecision(false));
                reject("estimate required", () -> c.recordDecision(true));
                eq(Status.DECLINED, c.status);
                eq(6500L, c.total);
            });
            test("T10 replacement quote", () -> {
                var c = ready();
                c.estimateCost(PLAN, DAY);
                reject("draft only", () ->
                    c.estimateCost(List.of(new Consultation(8)), DAY.plusDays(2)));
                eq(6500L, c.total);
                eq(DAY, c.plannedEnd);
                eq(Status.ESTIMATED, c.status);
            });
        }
        static void workflow() {
            test("T11 online approval and complete report", () -> {
                var output = new ArrayList<String>();
                var app = booked(Lhm::lookup, output::add);
                var c = app.course("C1");
                eq("A1", c.appointment.id());
                eq("D07", c.contact.id());
                eq(Set.of("Flag A", "Flag B"),
                   app.reviewHistory("C1", h -> true));
                eq(1, output.size());
                eq(List.of("History for P01", "Consultation / 2026-01",
                    "  2026-01-03 Visit A [Flag A]",
                    "  2026-01-22 Visit B [Flag B]", "Vaccination / 2026-04",
                    "  2026-04-02 Visit C [Flag A]",
                    "Recorded flags: [Flag A, Flag B]"),
                    output.get(0).lines().toList());
                eq(6500L, app.estimateCost("C1", PLAN, DAY.plusDays(7)));
                eq(Status.CONFIRMED, app.recordCostDecision("C1", true));
                eq(DAY.plusDays(7), c.plannedEnd);
            });
            test("T12 walk-in, empty history and decline", () -> {
                var out = new StringBuilder();
                var app = session(Lhm::lookup, out::append);
                var r = app.requestAppointment("P02", Channel.WALK_IN);
                eq(Channel.WALK_IN, app.appointments.get(r.appointmentId()).channel());
                eq(Set.of(), app.reviewHistory(r.courseId(), h -> true));
                eq(true, out.toString().contains("allergy status unknown"));
                eq(2000L, app.estimateCost("C1", List.of(new Consultation(1)), DAY));
                eq(Status.DECLINED, app.recordCostDecision("C1", false));
            });
            test("T13 no free contact", () -> {
                var app = booked(Lhm::lookup, t -> {});
                var r = app.requestAppointment("P02", Channel.WALK_IN);
                eq(new Receipt("A2", null), r);
                eq("P02", app.appointments.get("A2").patient().id());
                eq(1, app.courses.size());
            });
            test("T14 bad request and unknown course", () -> {
                var app = session(Lhm::lookup, t -> {});
                reject("request", () -> app.requestAppointment("P99", Channel.ONLINE));
                reject("request", () -> app.requestAppointment("P01", null));
                reject("unknown course", () -> app.recordCostDecision("C9", true));
                eq(0, app.appointments.size());
                eq(1, app.free.size());
            });
            test("T15 outage and same-course retry", () -> {
                var replies = Arrays.asList(null, SAMPLE).iterator();
                var prints = new ArrayList<String>();
                var app = booked(id -> replies.next(), prints::add);
                reject("unavailable", () -> app.reviewHistory("C1", h -> true));
                reject("review required", () -> app.estimateCost("C1", PLAN, DAY));
                unpriced(app.course("C1"));
                app.reviewHistory("C1", h -> true);
                eq(6500L, app.estimateCost("C1", PLAN, DAY));
                eq(1, prints.size());
                eq(1, app.appointments.size());
            });
            test("T16 patient mismatch", () -> badSource(EMPTY, "wrong record"));
            test("T17 stale response", () ->
                badSource(new MedicalHistory("P01", DAY.minusDays(1), List.of()),
                          "stale"));
            test("T18 acknowledgement required", () -> {
                var app = booked(Lhm::lookup, t -> {});
                reject("unacknowledged", () -> app.reviewHistory("C1", h -> false));
                reject("review required", () -> app.estimateCost("C1", PLAN, DAY));
                app.reviewHistory("C1", h -> true);
                reject("already reviewed", () -> app.reviewHistory("C1", h -> true));
            });
            test("T19 output failure", () -> {
                var app = booked(Lhm::lookup, t -> {
                    throw new IllegalStateException("printer offline");
                });
                reject("printer offline", () -> app.reviewHistory("C1", h -> true));
                eq(null, app.course("C1").reviewed);
                unpriced(app.course("C1"));
            });
        }

        static void race() throws Exception {
            System.out.println("RUN T20 two callers, one slot (100 rounds)");
            var pool = Executors.newFixedThreadPool(2);
            try {
                for (int i = 0; i < 100; i++) {
                    var app = session(Lhm::lookup, t -> {});
                    var gate = new CyclicBarrier(2);
                    var a = pool.submit(() -> {
                        gate.await(5, TimeUnit.SECONDS);
                        return app.requestAppointment("P01", Channel.ONLINE);
                    });
                    var b = pool.submit(() -> {
                        gate.await(5, TimeUnit.SECONDS);
                        return app.requestAppointment("P02", Channel.WALK_IN);
                    });
                    var x = a.get(10, TimeUnit.SECONDS);
                    var y = b.get(10, TimeUnit.SECONDS);
                    eq(true, (x.courseId() == null) ^ (y.courseId() == null));
                    eq(false, x.appointmentId().equals(y.appointmentId()));
                    eq(2, app.appointments.size());
                    eq(1, app.courses.size());
                    eq(0, app.free.size());
                }
                passed++;
            } finally { pool.shutdownNow(); }
        }

        static void runAll() throws Exception {
            prices();
            workflow();
            race();
            System.out.println("PASS " + passed + " / 20");
        }
    }
}
