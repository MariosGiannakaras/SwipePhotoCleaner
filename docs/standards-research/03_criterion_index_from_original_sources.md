# Criterion index derived from the verified original research

**Provenance (2026-12-30):** This is a new, mechanically derived navigation index, not the original 03_unified_audit_checklist.md. The two unchanged research files below are authoritative for each criterion's exact Greek category, applicability/trade-offs, verification method, acceptance and sources. Original 03 (recorded SHA-256 `75d10b505271c48e190a8601308904b8b71fdd188fcda2ecfee7fcb460846d6d`) was not supplied; do not claim its bytes or checklist-specific wording were recovered. If it is recovered later, retain it verbatim and reconcile any additional instructions. No replacement standard has been invented.

- [01_clean_code_architecture_standards.md](01_clean_code_architecture_standards.md) — 66 criteria; original SHA-256 `848af9a918d2805639fd3a49dcbde31e579b7e2619f1e828eda024c08b58d84b`, verified Git blob `1b928275e9b45e872d5d3deed66057dd13aae67d`.
- [02_android_ui_ux_standards.md](02_android_ui_ux_standards.md) — 56 criteria; original SHA-256 `38708ebfa08877a08ef54ec4ac267a72811ff1d54798de060fc3b5282c0e88e1`, verified Git blob `0ac8324dbc28d61f7c401d76d8a2f49d27dddc00`.

All 122 IDs, titles and categories below are extracted from original `#### ID — title` and `**Κατηγορία:**` fields. Each original section contains exact verification and acceptance, not a summary. The categories match the previously recorded aggregate (7 M-P, 38 M-Q, 70 R, 7 O). Applicability must be decided against the actual feature, supported scope and distribution; category is not defect severity. Keep changing audit dispositions in the [existing standards audit](../whole-app-standards-review-2026-12-29.md), not in these static research inputs. Use the existing audit status vocabulary and release gates; do not assume PASS, require unrelated features or treat every PARTIAL as a blocker.

| ID | Original category | Original criterion / direct link to verification and acceptance |
|---|---|---|
| CC-01 | R | [Ονόματα που εκφράζουν πρόθεση και έννοιες του domain](01_clean_code_architecture_standards.md#cc-01) |
| CC-02 | R | [Συνοχή ευθύνης και απλή ροή ελέγχου](01_clean_code_architecture_standards.md#cc-02) |
| CC-03 | R | [Μία έγκυρη υλοποίηση κάθε κοινής επιχειρησιακής γνώσης](01_clean_code_architecture_standards.md#cc-03) |
| CC-04 | R | [Σχόλια και τεκμηρίωση εξηγούν το γιατί, τα συμβόλαια και τις παγίδες](01_clean_code_architecture_standards.md#cc-04) |
| CC-05 | R | [Συνεπές style, idioms και αυτοματοποιήσιμοι κανόνες](01_clean_code_architecture_standards.md#cc-05) |
| CC-06 | R | [Ρητή μοντελοποίηση απουσίας, αποτυχίας και έγκυρων καταστάσεων](01_clean_code_architecture_standards.md#cc-06) |
| CC-07 | R | [Περιορισμός δημόσιου API και μεταβλητής κατάστασης](01_clean_code_architecture_standards.md#cc-07) |
| CC-08 | R | [Σταδιακό refactoring με διατήρηση συμπεριφοράς](01_clean_code_architecture_standards.md#cc-08) |
| AR-01 | R | [Διαχωρισμός UI, κανόνων εφαρμογής και πρόσβασης σε δεδομένα](01_clean_code_architecture_standards.md#ar-01) |
| AR-02 | R | [Οριοθετημένη πρόσβαση δεδομένων μέσω repository ή ισοδύναμου API](01_clean_code_architecture_standards.md#ar-02) |
| AR-03 | R | [Μία αυθεντική πηγή ανά είδος κατάστασης](01_clean_code_architecture_standards.md#ar-03) |
| AR-04 | R | [Προβλέψιμη ροή συμβάντων και UI state](01_clean_code_architecture_standards.md#ar-04) |
| AR-05 | R | [State holder με κατάλληλο lifecycle](01_clean_code_architecture_standards.md#ar-05) |
| AR-06 | O | [Domain/use-case layer μόνο με ουσιαστική αξία](01_clean_code_architecture_standards.md#ar-06) |
| AR-07 | R | [Ρητές εξαρτήσεις και δυνατότητα αντικατάστασης στα κρίσιμα boundaries](01_clean_code_architecture_standards.md#ar-07) |
| AR-08 | O | [Modularization ανά πραγματική ανάγκη](01_clean_code_architecture_standards.md#ar-08) |
| AR-09 | R | [Συμβόλαια και μετασχηματισμός μοντέλων στα ουσιαστικά boundaries](01_clean_code_architecture_standards.md#ar-09) |
| RE-01 | M-Q | [Προστασία ακεραιότητας κρίσιμων μεταβολών](01_clean_code_architecture_standards.md#re-01) |
| RE-02 | M-Q | [Έλεγχος επανάληψης και ανταγωνιστικών ενεργειών](01_clean_code_architecture_standards.md#re-02) |
| RE-03 | M-Q | [Αναμενόμενα σφάλματα αντιμετωπίζονται ρητά](01_clean_code_architecture_standards.md#re-03) |
| RE-04 | M-Q | [Σωστή ακύρωση ασύγχρονων ενεργειών](01_clean_code_architecture_standards.md#re-04) |
| RE-05 | R | [Δομημένη concurrency και ρητό ownership scope](01_clean_code_architecture_standards.md#re-05) |
| RE-06 | M-Q | [Επαναφορά κρίσιμου UI state](01_clean_code_architecture_standards.md#re-06) |
| RE-07 | M-Q | [Ασφαλής αναβάθμιση επίμονων δεδομένων](01_clean_code_architecture_standards.md#re-07) |
| RE-08 | R | [Κατάλληλο API για background work](01_clean_code_architecture_standards.md#re-08) |
| RE-09 | R | [Συνειδητή πολιτική offline και reconciliation](01_clean_code_architecture_standards.md#re-09) |
| RE-10 | M-Q | [Αποδέσμευση πόρων](01_clean_code_architecture_standards.md#re-10) |
| RE-11 | M-P | [Συμμόρφωση με πραγματικά εφαρμοστέες αλλαγές Android API](01_clean_code_architecture_standards.md#re-11) |
| SE-01 | R | [Threat model ανά assets, boundaries και κατάχρηση](01_clean_code_architecture_standards.md#se-01) |
| SE-02 | M-Q | [Least privilege και ελαχιστοποίηση ευαίσθητων δεδομένων](01_clean_code_architecture_standards.md#se-02) |
| SE-03 | M-P | [Τήρηση permission και consent μηχανισμών πλατφόρμας](01_clean_code_architecture_standards.md#se-03) |
| SE-04 | M-Q | [Ελεγχόμενα exported components και IPC](01_clean_code_architecture_standards.md#se-04) |
| SE-05 | M-Q | [Έλεγχος μη έμπιστων εισόδων στα trust boundaries](01_clean_code_architecture_standards.md#se-05) |
| SE-06 | M-Q | [Ευαίσθητα δεδομένα σε κατάλληλη αποθήκευση και διαμοιρασμό](01_clean_code_architecture_standards.md#se-06) |
| SE-07 | M-Q | [Καμία μυστική διαπιστευτηρία στο client artifact ή VCS](01_clean_code_architecture_standards.md#se-07) |
| SE-08 | M-Q | [Ασφαλείς επικοινωνίες και επαλήθευση ταυτότητας endpoint](01_clean_code_architecture_standards.md#se-08) |
| SE-09 | O | [Certificate pinning ή πρόσθετη σκλήρυνση βάσει κινδύνου](01_clean_code_architecture_standards.md#se-09) |
| SE-10 | M-Q | [Ορθή authorization και authentication όπου υπάρχουν προστατευμένες λειτουργίες](01_clean_code_architecture_standards.md#se-10) |
| SE-11 | M-Q | [Κρυπτογραφία με κατάλληλα καθιερωμένα primitives](01_clean_code_architecture_standards.md#se-11) |
| SE-12 | M-Q | [Logs, crash reports, analytics και backups χωρίς ανεπιθύμητη έκθεση](01_clean_code_architecture_standards.md#se-12) |
| SE-13 | R | [Διαχείριση dependencies και γνωστών ευπαθειών](01_clean_code_architecture_standards.md#se-13) |
| SE-14 | R | [Ακεραιότητα build dependencies και release διαδικασίας](01_clean_code_architecture_standards.md#se-14) |
| SE-15 | M-Q | [Release configuration χωρίς debug παρακάμψεις](01_clean_code_architecture_standards.md#se-15) |
| SE-16 | O | [Anti-tamper, obfuscation και runtime integrity βάσει threat model](01_clean_code_architecture_standards.md#se-16) |
| SE-17 | R | [Διαδικασία αναφοράς, triage και διόρθωσης ευπαθειών](01_clean_code_architecture_standards.md#se-17) |
| SE-18 | M-P | [Ακριβείς δηλώσεις απορρήτου και δικαιώματα χρήστη όπου απαιτούνται](01_clean_code_architecture_standards.md#se-18) |
| SE-19 | M-P | [Έγκυρη υπογραφή και διατήρηση δυνατότητας ασφαλούς update](01_clean_code_architecture_standards.md#se-19) |
| PF-01 | M-Q | [Main thread χωρίς blocking κρίσιμων interactions](01_clean_code_architecture_standards.md#pf-01) |
| PF-02 | R | [Μετρήσεις πριν από βελτιστοποίηση](01_clean_code_architecture_standards.md#pf-02) |
| PF-03 | R | [Startup με γρήγορο πρώτο frame και πραγματική ετοιμότητα](01_clean_code_architecture_standards.md#pf-03) |
| PF-04 | R | [Ομαλό rendering βάσει frame deadlines](01_clean_code_architecture_standards.md#pf-04) |
| PF-05 | M-Q | [Φραγμένη χρήση μνήμης και εικόνων](01_clean_code_architecture_standards.md#pf-05) |
| PF-06 | R | [Αναλογικό κόστος μεγάλων συλλογών και I/O](01_clean_code_architecture_standards.md#pf-06) |
| PF-07 | R | [Βελτιστοποίηση Compose ή Views με εργαλεία του αντίστοιχου toolkit](01_clean_code_architecture_standards.md#pf-07) |
| PF-08 | R | [Ενεργειακή αποδοτικότητα και περιορισμένα background wakeups](01_clean_code_architecture_standards.md#pf-08) |
| PF-09 | O | [Baseline/Startup Profiles και R8 optimization όπου αποδίδουν](01_clean_code_architecture_standards.md#pf-09) |
| PF-10 | R | [Field observability για σταθερότητα και performance](01_clean_code_architecture_standards.md#pf-10) |
| QA-01 | R | [Στρατηγική δοκιμών βάσει ρίσκου και fidelity](01_clean_code_architecture_standards.md#qa-01) |
| QA-02 | R | [Behavior tests για επιχειρησιακούς κανόνες και όρια](01_clean_code_architecture_standards.md#qa-02) |
| QA-03 | R | [Integration tests πραγματικών boundaries](01_clean_code_architecture_standards.md#qa-03) |
| QA-04 | R | [Κρίσιμες διαδρομές χρήστη end-to-end](01_clean_code_architecture_standards.md#qa-04) |
| QA-05 | R | [Ντετερμινιστικά tests για χρόνο και concurrency](01_clean_code_architecture_standards.md#qa-05) |
| QA-06 | R | [Regression tests στο κατάλληλο επίπεδο για σημαντικά bugs](01_clean_code_architecture_standards.md#qa-06) |
| QA-07 | R | [CI και στατική ανάλυση ως αναλογικά quality gates](01_clean_code_architecture_standards.md#qa-07) |
| QA-08 | M-Q | [Έλεγχος τελικού release artifact και συμβατότητας](01_clean_code_architecture_standards.md#qa-08) |
| QA-09 | M-P | [Τήρηση ισχυουσών απαιτήσεων διανομής](01_clean_code_architecture_standards.md#qa-09) |
| UX-01 | R | [Σχεδιασμός βάσει πραγματικών στόχων και mental models](02_android_ui_ux_standards.md#ux-01) |
| UX-02 | R | [Σαφής ιεράρχηση πληροφορίας και ενεργειών](02_android_ui_ux_standards.md#ux-02) |
| UX-03 | R | [Αναγνωρίσιμη ορολογία και συνεπές περιεχόμενο](02_android_ui_ux_standards.md#ux-03) |
| UX-04 | R | [Discoverability, recognition και progressive disclosure](02_android_ui_ux_standards.md#ux-04) |
| UX-05 | R | [Αποδοτικότητα πραγματικών user flows](02_android_ui_ux_standards.md#ux-05) |
| UX-06 | R | [Βοήθεια στο κατάλληλο σημείο και ελάχιστο onboarding](02_android_ui_ux_standards.md#ux-06) |
| UX-07 | M-Q | [Σαφής ενημέρωση και ελεύθερη επιλογή σε consent και κρίσιμες ενέργειες](02_android_ui_ux_standards.md#ux-07) |
| VI-01 | R | [Συνεπές σύστημα οπτικών ρόλων](02_android_ui_ux_standards.md#vi-01) |
| VI-02 | R | [Σημασιολογικό χρώμα με ελεγχόμενη παλέτα](02_android_ui_ux_standards.md#vi-02) |
| VI-03 | R | [Τυπογραφική ιεραρχία και αναγνωσιμότητα](02_android_ui_ux_standards.md#vi-03) |
| VI-04 | R | [Ρυθμός spacing, alignment και grouping](02_android_ui_ux_standards.md#vi-04) |
| VI-05 | R | [Συνεπής χρήση standard ή ισοδύναμων components](02_android_ui_ux_standards.md#vi-05) |
| VI-06 | R | [Κατάλληλη προβολή primary/secondary/destructive actions](02_android_ui_ux_standards.md#vi-06) |
| VI-07 | R | [Συνεπή σχήματα, επιφάνειες και elevation](02_android_ui_ux_standards.md#vi-07) |
| VI-08 | R | [Συνεπή και αναγνωρίσιμα icons](02_android_ui_ux_standards.md#vi-08) |
| VI-09 | R | [Υποστήριξη light/dark theme σε συνολική εμπειρία](02_android_ui_ux_standards.md#vi-09) |
| VI-10 | O | [Dynamic color και προαιρετική έκφραση Material 3](02_android_ui_ux_standards.md#vi-10) |
| VI-11 | R | [Ποιότητα εικόνων και visual assets](02_android_ui_ux_standards.md#vi-11) |
| IN-01 | M-Q | [Άμεσο αντιληπτό feedback για ενέργειες](02_android_ui_ux_standards.md#in-01) |
| IN-02 | R | [Σαφείς interactive states και affordances](02_android_ui_ux_standards.md#in-02) |
| IN-03 | M-Q | [Διακριτές loading, empty, error και success καταστάσεις](02_android_ui_ux_standards.md#in-03) |
| IN-04 | M-Q | [Πρόληψη λάθους σε σημαντική ή μη αναστρέψιμη ενέργεια](02_android_ui_ux_standards.md#in-04) |
| IN-05 | R | [Κατάλληλη χρήση dialogs, snackbars και inline feedback](02_android_ui_ux_standards.md#in-05) |
| IN-06 | M-Q | [Ανακτήσιμα σφάλματα με σαφές μήνυμα](02_android_ui_ux_standards.md#in-06) |
| IN-07 | R | [Συνεπές navigation model και προβλέψιμο start destination](02_android_ui_ux_standards.md#in-07) |
| IN-08 | M-Q | [Back/Up και deep-link συνέχεια συμβατή με Android](02_android_ui_ux_standards.md#in-08) |
| IN-09 | M-P | [Συμβατότητα με predictive back και system gestures όπου επιβάλλεται από API](02_android_ui_ux_standards.md#in-09) |
| IN-10 | R | [Motion που εξηγεί σχέση, κατάσταση και μετάβαση](02_android_ui_ux_standards.md#in-10) |
| IN-11 | R | [Κατάλληλη και μη καταχρηστική απτική ανατροφοδότηση](02_android_ui_ux_standards.md#in-11) |
| IN-12 | R | [Permission request στο σημείο της ανάγκης](02_android_ui_ux_standards.md#in-12) |
| IN-13 | R | [Εργονομία controls και συχνών ενεργειών](02_android_ui_ux_standards.md#in-13) |
| AC-01 | R | [Touch targets τουλάχιστον 48 × 48 dp κατά Android σύσταση](02_android_ui_ux_standards.md#ac-01) |
| AC-02 | M-Q | [Επαρκές text contrast](02_android_ui_ux_standards.md#ac-02) |
| AC-03 | M-Q | [Επαρκές non-text contrast και μη αποκλειστική χρήση χρώματος](02_android_ui_ux_standards.md#ac-03) |
| AC-04 | M-Q | [Κείμενο που σέβεται user font scaling](02_android_ui_ux_standards.md#ac-04) |
| AC-05 | M-Q | [Προσβάσιμα ονόματα, ρόλοι, τιμές και καταστάσεις](02_android_ui_ux_standards.md#ac-05) |
| AC-06 | M-Q | [Λογική σειρά focus και ανάγνωσης](02_android_ui_ux_standards.md#ac-06) |
| AC-07 | M-Q | [Ορατό focus και μη απόκρυψή του](02_android_ui_ux_standards.md#ac-07) |
| AC-08 | M-Q | [Ισοδύναμη εναλλακτική σε gesture-only και drag-only λειτουργίες](02_android_ui_ux_standards.md#ac-08) |
| AC-09 | M-Q | [Ανακοίνωση σημαντικών δυναμικών αλλαγών](02_android_ui_ux_standards.md#ac-09) |
| AC-10 | M-Q | [Προσαρμογή κίνησης και αποφυγή επικίνδυνων flashes](02_android_ui_ux_standards.md#ac-10) |
| AC-11 | M-Q | [Προσβάσιμες εισαγωγές και σαφής validation](02_android_ui_ux_standards.md#ac-11) |
| AC-12 | R | [Συνδυασμός automated και manual accessibility validation](02_android_ui_ux_standards.md#ac-12) |
| AD-01 | M-Q | [Βασική λειτουργικότητα σε διαθέσιμο window size και προσανατολισμό](02_android_ui_ux_standards.md#ad-01) |
| AD-02 | R | [Layouts βάσει τρέχοντος window, όχι μόνο συσκευής ή orientation](02_android_ui_ux_standards.md#ad-02) |
| AD-03 | R | [Εκμετάλλευση μεγάλου χώρου με κατάλληλη πυκνότητα και panes](02_android_ui_ux_standards.md#ad-03) |
| AD-04 | R | [Responsive navigation με σταθερή σημασία destinations](02_android_ui_ux_standards.md#ad-04) |
| AD-05 | M-P | [System insets και edge-to-edge σύμφωνα με εφαρμοστέα platform rules](02_android_ui_ux_standards.md#ad-05) |
| AD-06 | M-Q | [Διατήρηση context και user state σε adaptive transitions](02_android_ui_ux_standards.md#ad-06) |
| AD-07 | R | [Υποστήριξη εναλλακτικών συσκευών εισόδου](02_android_ui_ux_standards.md#ad-07) |
| AD-08 | O | [Ειδικές εμπειρίες για foldables, multitasking, stylus και drag-and-drop](02_android_ui_ux_standards.md#ad-08) |
| AD-09 | R | [Localizable UI strings, locale-sensitive formats και RTL](02_android_ui_ux_standards.md#ad-09) |
| AD-10 | R | [Έλεγχος πραγματικής οθόνης, density και input constraints](02_android_ui_ux_standards.md#ad-10) |
| UV-01 | R | [Αξιολόγηση με πραγματικές εργασίες και μετρήσιμη χρηστικότητα](02_android_ui_ux_standards.md#uv-01) |
| UV-02 | R | [Semantic, screenshot και interaction tests με διαφορετικούς ρόλους](02_android_ui_ux_standards.md#uv-02) |
| UV-03 | R | [Μετρήσιμη αντιληπτή responsiveness](02_android_ui_ux_standards.md#uv-03) |
