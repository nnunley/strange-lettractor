(ns attractor.rt.impl.portable.eval-subset
  "The portable subset that model-written code runs in (design: Model-written
   code). Everything here works on raw, unexpanded forms.

   check     the first symbol outside the subset, as a violation map, or nil.
   qualify   the form with every allowlisted reference fully qualified and
             try written as attractor.rt.error/try*, so it evaluates the same
             whatever namespace is current.
   add-checkpoints  (check-sym) at every recur, fn entry and call head, and at
             the start of each iteration of the looping macros.

   Rules of the checker:
   - A symbol is a local (bound by fn, let, loop, letfn, the binding macros,
     catch or destructuring, and only inside the scope that binds it), an
     allowlisted name, or a violation. A qualified symbol is never a local.
   - No local may take the name of an allowlisted macro, a special form or
     `.` (reserved-names): check and add-checkpoints recognise those by
     name, so a local shadowing one would make them disagree with each other
     and with the compiler. Binding one is a violation naming the symbol.
   - Quoted forms and case test constants are data.
   - Keywords, strings, numbers, characters, regexes, booleans and nil are
     literals and always allowed.
   - Metadata on a vector, map or set literal is evaluated, so it is checked.
   - Threading macros (-> ->> some-> some->> cond-> cond->> as->) are
     expanded into nested calls and lets first (expand-threading), so check,
     qualify and add-checkpoints see only ordinary forms.")

;; Allowlisted macros. Each one's let-go expansion was macroexpanded on the
;; pinned runtime and uses only special forms, allowlisted functions and
;; private let-go helpers that do not reach the host (noted per macro):
;;   fn -> fn*; let -> let* (destructuring: nth, get, seq, first, next);
;;   loop -> loop* + let*; letfn -> let, atom, fn, apply, deref, reset!;
;;   when when-not if-not -> if, do; cond -> if; condp -> if + the predicate;
;;   case -> let, cond, =, quote; and or -> let, if;
;;   -> ->> as-> -> nested calls / let; some-> some->> cond-> cond->> -> let,
;;   if, nil?; if-let when-let if-some when-some -> let, if, nil?;
;;   when-first -> when-let, seq, first; doseq -> let, loop, seq, first,
;;   next, when, recur; dotimes -> let, loop, <, inc, recur;
;;   while -> loop*, when, recur; for -> atom, reset!, fn, lazy-seq, when-let,
;;   seq, first, rest, deref and the helper concat-list;
;;   lazy-seq -> lazy-seq* + fn; delay -> delay* + fn; comment -> nil.
(def ^:private core-macros
  '#{fn let loop letfn when when-not if-not cond condp case and or
     -> ->> as-> some-> some->> cond-> cond->> if-let when-let if-some when-some
     when-first doseq dotimes while for lazy-seq delay comment})

(def ^:private core-fns
  '#{+ - * / quot rem mod inc dec max min abs = == not= < > <= >= compare
     zero? pos? neg? even? odd? number? integer? int? float? double? ratio?
     nat-int? pos-int? neg-int? int long double num
     bit-and bit-or bit-xor bit-not bit-shift-left bit-shift-right
     rand rand-int rand-nth shuffle
     nil? some? true? false? boolean? string? keyword? symbol? map? vector? set?
     seq? coll? sequential? associative? fn? ifn? char? list? empty? not-empty
     every? not-every? some not-any? contains? distinct? identical? counted?
     not boolean identity constantly complement comp partial juxt fnil
     every-pred some-fn memoize trampoline
     str subs name namespace keyword symbol char pr-str prn-str print-str
     parse-long parse-double parse-boolean re-find re-matches re-seq re-pattern
     list list* vector vec hash-map hash-set set sorted-map sorted-set zipmap
     frequencies group-by partition-by
     count first second last butlast rest next nnext fnext ffirst nth nthrest
     nthnext take drop take-while drop-while take-last drop-last take-nth
     split-at split-with
     conj cons concat into assoc assoc-in dissoc disj get get-in update
     update-in merge merge-with select-keys keys vals key val find
     update-keys update-vals
     map mapv map-indexed mapcat filter filterv remove keep keep-indexed
     reduce reduce-kv reductions transduce sequence completing
     range repeat repeatedly iterate cycle interleave interpose distinct dedupe
     flatten partition partition-all sort sort-by reverse seq rseq empty peek
     pop subvec replace max-key min-key
     apply doall dorun run!
     atom swap! reset! deref swap-vals! reset-vals! compare-and-set!
     promise deliver realized? force
     ex-info ex-data ex-message ex-cause
     meta with-meta hash})

(def ^:private special-forms
  "Special forms model code may use; they stay unqualified."
  '#{if do let* loop* fn* recur quote throw try catch finally})

(def ^:private forbidden-specials
  "Special forms that are never allowed, in operator position or as values."
  '#{def var set! . new monitor-enter monitor-exit letfn* case* deftype* reify*
     import*})

(def ^:private library-fns
  {'clojure.string
   '#{blank? capitalize ends-with? escape includes? index-of join last-index-of
      lower-case replace replace-first reverse split split-lines starts-with?
      trim triml trimr upper-case}
   'clojure.set
   '#{difference intersection map-invert project rename-keys
      select subset? superset? union}
   'attractor.rt.text
   '#{utf8-bytes utf8-string sha256-hex now-ms nanotime base64-encode
      base64-decode parse-http-date utc-ms epoch-ms->utc-fields}
   'attractor.rt.json
   '#{read write}})

(def aliases
  "Namespace names model code may write, each with its canonical namespace."
  {'clojure.core 'clojure.core
   'clojure.string 'clojure.string 'str 'clojure.string
   'clojure.set 'clojure.set 'set 'clojure.set
   'attractor.rt.text 'attractor.rt.text 'text 'attractor.rt.text
   'attractor.rt.json 'attractor.rt.json 'json 'attractor.rt.json})

(defn allowed-symbols
  "Every name model code may refer to: the special forms, unqualified, and
   every allowlisted function and macro, fully qualified."
  []
  (into special-forms
        (concat (map #(symbol "clojure.core" (name %)) (concat core-fns core-macros))
                (for [[ns-sym names] library-fns n names] (symbol (name ns-sym) (name n))))))

(def ^:private allowed-qualified (delay (set (filter namespace (allowed-symbols)))))

(def subset-summary
  (str "Model code runs in a portable subset of Clojure: clojure.core without host "
       "interop, eval, load, intern, def, var, set!, binding, printing or namespace "
       "functions; clojure.string (as str), clojure.set (as set), attractor.rt.text "
       "(as text) and attractor.rt.json (as json). Bind helpers with let, fn or "
       "letfn. Reach files, processes and other host capabilities through the "
       "functions in env (and args in a tool)."))

(defn- violation [sym why]
  {:category :subset-violation
   :symbol sym
   :message (str "`" sym "` " why ". " subset-summary)})

(defn- interop-symbol? [sym]
  (let [n (name sym) ns-part (namespace sym)]
    (or (and (nil? ns-part) (> (count n) 1)
             (or (= \. (first n)) (= \. (last n))))
        (and ns-part (some? (re-find #"^[A-Z]" ns-part))))))

(defn- reason [sym]
  (cond
    (interop-symbol? sym) "is host interop, which model code cannot use"
    (contains? forbidden-specials sym) "is not available in model code"
    (namespace sym)
    (if (contains? aliases (symbol (namespace sym)))
      "is not in the allowed part of its namespace"
      (str "is in namespace " (namespace sym) ", which model code cannot use"))
    :else "is neither a local nor an allowed function"))

(defn- core-name
  "The unqualified name of sym when it names clojure.core (written bare or
   as clojure.core/x), else nil."
  [sym]
  (when (symbol? sym)
    (cond (nil? (namespace sym)) sym
          (= "clojure.core" (namespace sym)) (symbol (name sym)))))

(defn- resolve-ref
  "The qualified symbol model code means by sym, or a violation."
  [sym locals]
  (cond
    (contains? locals sym) sym
    (and (nil? (namespace sym)) (contains? special-forms sym)) sym
    (nil? (namespace sym))
    (let [q (symbol "clojure.core" (name sym))]
      (if (and (not (contains? forbidden-specials sym)) (contains? @allowed-qualified q))
        q
        {:violation (violation sym (reason sym))}))
    :else
    (let [canonical (get aliases (symbol (namespace sym)))
          q (when canonical (symbol (name canonical) (name sym)))]
      (if (and q (contains? @allowed-qualified q))
        q
        {:violation (violation sym (reason sym))}))))

;; The walker returns the qualified form and records the first violation in
;; the `found` atom; once one is found the rest of the walk is irrelevant.

(declare walk)

(defn- fail! [found v] (when (nil? @found) (reset! found v)) nil)

(defn- walk-all [forms locals found] (mapv #(walk % locals found) forms))

(def ^:private reserved-names
  "Names no local may take: every allowlisted macro and special form, which
   walk, expand-threading and checkpoints handle by name, and `.`."
  (into (conj special-forms '.) core-macros))

(defn- local-name?
  "True for a symbol a binding form may introduce: an unqualified one that is
   neither interop-shaped nor reserved. let-go applies dot sugar (.method,
   Name.) before it looks up locals, so a local named like interop would
   still be interop."
  [x]
  (and (symbol? x) (nil? (namespace x)) (not (interop-symbol? x))
       (not (contains? reserved-names x))))

(defn- reserved-violation
  "The violation for binding a reserved name."
  [sym]
  (violation sym "names a macro or special form, so it cannot be bound as a local"))

(defn- bind-names
  "Symbols named by a :keys/:strs/:syms vector entry."
  [entry]
  (cond (symbol? entry) [(symbol (name entry))]
        (keyword? entry) [(symbol (name entry))]
        :else []))

(defn- pattern
  "Walks a binding pattern: returns [pattern' locals'] where locals' adds the
   symbols it binds. Expressions inside it (:or defaults, map lookup keys)
   are checked against the outer locals."
  [pat outer locals found]
  (cond
    (symbol? pat)
    (if-not (local-name? pat)
      (do (fail! found (if (contains? reserved-names pat)
                         (reserved-violation pat)
                         (violation pat "cannot be bound as a local")))
          [pat locals])
      [pat (conj locals pat)])

    (vector? pat)
    (loop [items (seq pat) out [] ls locals]
      (if-let [[p & more] items]
        (cond
          (= '& p) (recur more (conj out p) ls)
          (= :as p) (let [[p' ls'] (pattern (first more) outer ls found)]
                      (recur (next more) (conj out :as p') ls'))
          :else (let [[p' ls'] (pattern p outer ls found)] (recur more (conj out p') ls')))
        [out ls]))

    (map? pat)
    (reduce
      (fn [[out ls] [k v]]
        (cond
          (and (keyword? k) (contains? #{"keys" "strs" "syms"} (name k)) (vector? v))
          (let [names (mapcat bind-names v)]
            (doseq [n names :when (not (local-name? n))]
              (fail! found (if (contains? reserved-names n)
                             (reserved-violation n)
                             (violation n "cannot be bound as a local"))))
            [(assoc out k v) (into ls names)])
          (= :as k) (let [[v' ls'] (pattern v outer ls found)] [(assoc out k v') ls'])
          (= :or k) [(assoc out k (if (map? v)
                                    (zipmap (keys v) (walk-all (vals v) outer found))
                                    (do (fail! found (violation :or "must be a map")) v)))
                     ls]
          :else (let [[p' ls'] (pattern k outer ls found)]
                  [(assoc out p' (walk v outer found)) ls'])))
      [{} locals] pat)

    :else (do (fail! found (violation pat "is not a binding form")) [pat locals])))

(defn- bindings
  "Walks a let-style binding vector sequentially; returns [vector' locals']."
  [bvec locals found]
  (if-not (and (vector? bvec) (even? (count bvec)))
    (do (fail! found (violation 'let "needs a binding vector of pattern/value pairs"))
        [bvec locals])
    (reduce (fn [[out ls] [p v]]
              (let [v' (walk v ls found) [p' ls'] (pattern p ls ls found)]
                [(conj out p' v') ls']))
            [[] locals] (partition 2 bvec))))

(defn- seq-bindings
  "Walks a doseq/for binding vector with :let, :when and :while modifiers."
  [bvec locals found]
  (if-not (and (vector? bvec) (even? (count bvec)))
    (do (fail! found (violation 'for "needs a binding vector of pattern/value pairs"))
        [bvec locals])
    (reduce (fn [[out ls] [p v]]
              (cond
                (= :let p) (let [[v' ls'] (bindings v ls found)] [(conj out p v') ls'])
                (keyword? p) [(conj out p (walk v ls found)) ls]
                :else (let [v' (walk v ls found) [p' ls'] (pattern p ls ls found)]
                        [(conj out p' v') ls'])))
            [[] locals] (partition 2 bvec))))

(defn- fn-arity
  "Walks ([params] body...) with params bound."
  [[params & body] locals found]
  (if (vector? params)
    (let [[params' ls] (pattern params locals locals found)]
      (apply list params' (walk-all body ls found)))
    (do (fail! found (violation 'fn "needs a parameter vector")) nil)))

(defn- walk-fn [head [_ & more] locals found]
  (let [fname (when (symbol? (first more)) [(first more)])
        locals (into locals fname)
        more (if fname (rest more) more)]
    (cond
      (and fname (contains? reserved-names (first fname)))
      (fail! found (reserved-violation (first fname)))
      (and fname (not (local-name? (first fname))))
      (fail! found (violation (first fname) "cannot name a fn"))
      (vector? (first more)) (apply list head (concat fname (fn-arity more locals found)))
      (every? seq? more) (apply list head (concat fname (map #(fn-arity % locals found) more)))
      :else (fail! found (violation 'fn "needs a parameter vector")))))

(def ^:private threading-heads
  "Threading macros. expand-threading rewrites them into ordinary nested forms
   before checking or checkpointing, so the walker never sees a step."
  '#{-> ->> some-> some->> cond-> cond->> as->})

(defn- thread
  "step with x threaded in: as the first argument, or the last when last?;
   a step that is not a list becomes (step x)."
  [x step last?]
  (if (seq? step)
    (if last?
      (apply list (concat step [x]))
      (apply list (first step) x (rest step)))
    (list step x)))

(defn- expand-thread
  "The expansion of a threading form (op is its clojure.core name), with
   Clojure's semantics, or nil when the form is malformed."
  [op args]
  (let [[x & steps] args
        last? (contains? '#{->> some->> cond->>} op)
        g (gensym "thread__")]
    (when (seq args)
      (case op
        (-> ->>) (reduce #(thread %1 %2 last?) x steps)
        (some-> some->>)
        (list 'clojure.core/let
              (into [g x] (mapcat (fn [step]
                                    [g (list 'if (list 'clojure.core/nil? g) nil (thread g step last?))])
                                  steps))
              g)
        (cond-> cond->>)
        (when (even? (count steps))
          (list 'clojure.core/let
                (into [g x] (mapcat (fn [[test step]] [g (list 'if test (thread g step last?) g)])
                                    (partition 2 steps)))
                g))
        as->
        (when (seq steps)
          (let [[nm & forms] steps]
            (list 'clojure.core/let (into [nm x] (mapcat (fn [f] [nm f]) forms)) nm)))))))

(defn expand-threading
  "form with every threading macro (-> ->> some-> some->> cond-> cond->>
   as->) expanded into nested calls and lets, at any depth. Quoted forms and
   case test constants are data and stay as they are; a malformed threading
   form is left for the checker to reject."
  [form]
  (cond
    (and (seq? form) (seq form))
    (let [op (core-name (first form))]
      (cond
        (= 'quote op) form
        (= 'case op)
        (let [[head e & clauses] form
              default (when (odd? (count clauses)) [(expand-threading (last clauses))])]
          (apply list head (expand-threading e)
                 (concat (mapcat (fn [[t r]] [t (expand-threading r)]) (partition 2 clauses))
                         default)))
        (contains? threading-heads op)
        (if-let [e (expand-thread op (rest form))]
          (expand-threading e)
          (apply list (map expand-threading form)))
        :else (apply list (map expand-threading form))))
    (vector? form) (with-meta (mapv expand-threading form) (meta form))
    (map? form) (with-meta (into {} (map (fn [[k v]] [(expand-threading k) (expand-threading v)]) form))
                  (meta form))
    (set? form) (with-meta (set (map expand-threading form)) (meta form))
    :else form))

(defn- walk-special
  "Walks a form whose operator is the clojure.core name `op`, written `head`."
  [op head form locals found]
  (let [args (rest form)]
    (case op
      quote form
      (fn fn*) (walk-fn head form locals found)
      (let let* loop loop*)
      (let [[b ls] (bindings (first args) locals found)]
        (apply list head b (walk-all (rest args) ls found)))
      (when-let when-some when-first)
      (let [[b ls] (bindings (first args) locals found)]
        (apply list head b (walk-all (rest args) ls found)))
      (if-let if-some)
      (let [[b ls] (bindings (first args) locals found)]
        (apply list head b (walk (second args) ls found) (walk-all (nnext args) locals found)))
      (doseq for)
      (let [[b ls] (seq-bindings (first args) locals found)]
        (apply list head b (walk-all (rest args) ls found)))
      dotimes
      (let [[b ls] (bindings (first args) locals found)]
        (apply list head b (walk-all (rest args) ls found)))
      letfn
      (let [specs (first args)
            ls (into locals (keep #(when (seq? %) (first %)) specs))]
        (if-let [r (when (vector? specs)
                     (some #(when (and (seq? %) (contains? reserved-names (first %))) (first %))
                           specs))]
          (fail! found (reserved-violation r))
          (if (and (vector? specs) (every? #(and (seq? %) (local-name? (first %))) specs))
            (apply list head
                   (mapv #(rest (walk-fn 'fn (cons 'fn %) ls found)) specs)
                   (walk-all (rest args) ls found))
            (fail! found (violation 'letfn "needs a vector of (name [params] body) specs")))))
      case
      (let [[e & clauses] args
            pairs (partition 2 clauses)
            default (when (odd? (count clauses)) [(walk (last clauses) locals found)])]
        (apply list head (walk e locals found)
               (concat (mapcat (fn [[t r]] [t (walk r locals found)]) pairs) default)))
      try
      (apply list 'attractor.rt.error/try*
            (map (fn [f]
                   (let [h (when (seq? f) (core-name (first f)))]
                     (cond
                       (= 'catch h)
                       (let [[_ cls sym & body] f]
                         (cond
                           (not (contains? #{:all :errors} cls))
                           (fail! found (violation cls "is not a catch class model code can use; write (catch :all e ...) or (catch :errors e ...)"))
                           (contains? reserved-names sym)
                           (fail! found (reserved-violation sym))
                           (not (local-name? sym))
                           (fail! found (violation 'catch "needs a local name"))
                           :else (apply list 'catch cls sym (walk-all body (conj locals sym) found))))
                       (= 'finally h) (apply list 'finally (walk-all (rest f) locals found))
                       :else (walk f locals found))))
                 args)))))

(def ^:private walked-specially
  '#{quote fn fn* let let* loop loop* when-let when-some when-first if-let if-some
     doseq for dotimes letfn case try})

(defn- walk-meta [form locals found]
  (when-let [m (meta form)]
    (let [user (apply dissoc m [:line :column :end-line :end-column :file])]
      (when (seq user) (walk user locals found)))))

(defn- walk-ref [sym locals found]
  (let [r (resolve-ref sym locals)]
    (if (map? r) (fail! found (:violation r)) r)))

(defn- walk [form locals found]
  (cond
    @found nil
    (symbol? form) (walk-ref form locals found)
    (seq? form)
    (if (empty? form)
      form
      (let [head (first form)
            op (core-name head)
            local? (and (symbol? head) (nil? (namespace head)) (contains? locals head))]
        (cond
          (or (contains? forbidden-specials head) (and (symbol? head) (interop-symbol? head)))
          (fail! found (violation head (reason head)))
          (and op (not local?) (contains? threading-heads op))
          (fail! found (violation head "needs a value and well-formed steps"))
          (and op (contains? '#{quote fn* let* loop* try} op) (nil? (namespace head)))
          (walk-special op head form locals found)
          (and op (not local?) (contains? walked-specially op))
          (walk-special op (walk-ref head locals found) form locals found)
          :else (apply list (map #(walk % locals found) form)))))
    (vector? form) (do (walk-meta form locals found) (mapv #(walk % locals found) form))
    (map? form) (do (walk-meta form locals found)
                    (into {} (map (fn [[k v]] [(walk k locals found) (walk v locals found)]) form)))
    (set? form) (do (walk-meta form locals found) (set (map #(walk % locals found) form)))
    :else form))

(defn- analyze
  "[form' first-violation]. `allowed` names extra symbols that resolve to
   themselves, such as an inserted checkpoint function."
  [form allowed]
  (let [found (atom nil) out (walk (expand-threading form) (set allowed) found)]
    [out @found]))

(defn check
  "nil when every symbol in form is a local or allowlisted, else the first
   violation: {:category :subset-violation :symbol sym :message string}."
  [form]
  (second (analyze form #{})))

(defn qualify
  "form with every allowlisted reference fully qualified and try written as
   attractor.rt.error/try*; the symbols in `extra` (such as an inserted
   checkpoint function) pass through unchanged. Throws ex-info with the
   violation as data when form is outside the subset."
  [form extra]
  (let [[out v] (analyze form extra)]
    (when v (throw (ex-info (:message v) v)))
    out))

;; Checkpoints

(declare checkpoints)

(def ^:private unwrapped
  "Operators whose form is not wrapped in a checkpoint: today's special forms."
  '#{if do let* loop* fn* recur quote throw try catch finally})

(defn- checked [check-sym form] (list 'do (list check-sym) form))

(defn- fn-checkpoints [[head & more] check-sym]
  (let [fname (when (symbol? (first more)) [(first more)])
        more (if fname (rest more) more)
        arity (fn [[params & body]]
                (apply list params (list check-sym) (map #(checkpoints % check-sym) body)))]
    (if (vector? (first more))
      (apply list head (concat fname (arity more)))
      (apply list head (concat fname (map arity more))))))

(defn- binding-checkpoints
  "A doseq/for binding vector with every value and modifier expression run
   through a checkpoint, so each iteration at every level reaches one."
  [bvec check-sym]
  (vec (mapcat (fn [[p v]]
                 (if (= :let p)
                   [p (checkpoints v check-sym)]
                   [p (checked check-sym (checkpoints v check-sym))]))
               (partition 2 bvec))))

(defn- checkpoints [form check-sym]
  (let [walk #(checkpoints % check-sym)]
    (cond
      (vector? form) (mapv walk form)
      (map? form) (into {} (map (fn [[k v]] [(walk k) (walk v)]) form))
      (set? form) (set (map walk form))
      (and (seq? form) (seq form))
      (let [op (core-name (first form)) head (first form) args (rest form)
            body (fn [n] (map walk (drop n args)))]
        (case op
          quote form
          recur (checked check-sym (apply list head (map walk args)))
          (fn fn*) (fn-checkpoints form check-sym)
          letfn (checked check-sym
                         (apply list head (mapv #(rest (fn-checkpoints (cons 'fn %) check-sym))
                                                (first args))
                                (body 1)))
          case (let [[e & clauses] args
                     default (when (odd? (count clauses)) [(walk (last clauses))])]
                 (checked check-sym
                          (apply list head (walk e)
                                 (concat (mapcat (fn [[t r]] [t (walk r)]) (partition 2 clauses))
                                         default))))
          try (apply list head
                     (map (fn [f]
                            (if (and (seq? f) (contains? '#{catch finally} (core-name (first f))))
                              (let [keep-n (if (= 'catch (core-name (first f))) 3 1)]
                                (apply list (concat (take keep-n f) (map walk (drop keep-n f)))))
                              (walk f)))
                          args))
          while (checked check-sym (apply list head (walk (first args)) (list check-sym) (body 1)))
          dotimes (checked check-sym (apply list head (walk (first args)) (list check-sym) (body 1)))
          (doseq for) (checked check-sym
                               (apply list head (binding-checkpoints (first args) check-sym)
                                      (if (= 'for op)
                                        [(checked check-sym (walk (second args)))]
                                        (cons (list check-sym) (body 1)))))
          (let [walked (apply list (map walk form))]
            (if (contains? unwrapped op) walked (checked check-sym walked)))))
      :else form)))

(defn add-checkpoints
  "form with (check-sym) inserted at every recur, every fn entry and every
   call head, as evaluator.lg did after macroexpansion; on raw forms the
   looping macros (while, dotimes, doseq, for) also check once per
   iteration, since their recur is hidden in the expansion. Threading
   macros are expanded first (expand-threading)."
  [form check-sym]
  (checkpoints (expand-threading form) check-sym))
