(ns conformance.eval-subset-test
  "attractor.rt.eval: model-written code runs in a portable subset. check
   rejects anything outside the allowlist before evaluation, and checkpoints
   make authored loops stop when their scope is cancelled."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [attractor.rt.error :as err]
            [attractor.rt.eval :as reval]
            [attractor.rt.impl.portable.eval-subset :as subset]
            [attractor.rt.scope :as scope]
            [attractor.rt.text :as text]
            [attractor.rt.wait :as wait]))

(defn- violation-of
  "The ex-data of the violation eval-subset throws for code, or nil."
  [code]
  (err/try* (reval/eval-subset code {}) nil
            (catch :all e (when (= :subset-violation (:category (ex-data e))) (ex-data e)))))

(deftest rejects-host-interop
  (doseq [[code sym] [["(.toString 1)" '.toString]
                      ["(System/exit 0)" 'System/exit]
                      ["(os/sh \"ls\")" 'os/sh]
                      ["(new Object)" 'new]
                      ["(. \"abc\" toUpperCase)" '.]
                      ["(String. \"x\")" 'String.]]]
    (let [v (reval/check (read-string code))]
      (is (= :subset-violation (:category v)) code)
      (is (= sym (:symbol v)) code)
      (is (str/includes? (:message v) (str sym)) code))
    (is (= sym (:symbol (violation-of code))) code)))

(deftest rejects-unlisted-core
  (doseq [sym '[eval load-string intern alter-var-root set! def in-ns ns-resolve
                resolve var binding println read-string future]]
    (let [v (reval/check (list sym 1))]
      (is (= :subset-violation (:category v)) (str sym))
      (is (= sym (:symbol v)) (str sym))))
  (testing "the message names the symbol and says what is allowed"
    (let [msg (:message (reval/check '(eval (quote (+ 1 2)))))]
      (is (str/includes? msg "eval"))
      (is (str/includes? msg "clojure.string"))
      (is (str/includes? msg "env")))))

(deftest rejects-rt-fronts-other-than-text-and-json
  (is (= 'attractor.rt.fs/slurp (:symbol (reval/check '(attractor.rt.fs/slurp "x")))))
  (is (= 'attractor.rt.scope/sleep (:symbol (reval/check '(attractor.rt.scope/sleep 1)))))
  (is (nil? (reval/check '(attractor.rt.json/write {:a 1}))))
  (is (nil? (reval/check '(text/sha256-hex "x")))))

(deftest allows-subset-code
  (is (= 9 (reval/eval-subset "(reduce + (map inc [1 2 3]))" {})))
  (is (= "A-B" (reval/eval-subset "(str/join \"-\" (map str/upper-case [\"a\" \"b\"]))" {})))
  (is (= #{1 2 3} (reval/eval-subset "(set/union #{1} #{2 3})" {})))
  (is (= {"a" 1} (reval/eval-subset "(json/read (json/write {:a 1}))" {})))
  (is (= 42 (reval/eval-subset "((:f env) 41)" {:f inc})))
  (is (= [1 3] (reval/eval-subset "(vec (for [x (range 4) :when (odd? x)] x))" {})))
  (is (= 6 (reval/eval-subset "(letfn [(f [n] (if (zero? n) 0 (+ n (f (dec n)))))] (f 3))" {})))
  (is (= :b (reval/eval-subset "(case 'foo foo :b :c)" {})))
  (is (= 3 (reval/eval-subset "(-> 1 inc (+ 1))" {})))
  (is (= :caught (reval/eval-subset "(try (throw (ex-info \"x\" {})) (catch :all e :caught))" {})))
  (is (= [1 2 nil 9] (reval/eval-subset "(let [{:keys [a b c] :or {c nil}} {:a 1 :b 2} [_ d] [0 9]] [a b c d])" {}))))

(deftest locals-shadow-and-quote-is-data
  (is (nil? (reval/check '(let [eval inc] (eval 1)))) "a local named eval is the local")
  (is (= 2 (reval/eval-subset "(let [eval inc] (eval 1))" {})))
  (is (nil? (reval/check '(fn [os] (:sh os)))))
  (is (nil? (reval/check '(quote (os/sh "x")))) "quoted forms are data")
  (is (nil? (reval/check ''(eval x))))
  (is (= 'os/sh (:symbol (reval/check '(let [os {}] (os/sh)))))
      "a qualified symbol never names a local")
  (is (= 'eval (:symbol (reval/check '(do (let [eval inc] 1) (eval 1)))))
      "a let binding ends with its body")
  (is (= 'eval (:symbol (reval/check '(if-let [eval nil] 1 (eval 2)))))
      "the else branch of if-let does not see its binding")
  (is (= 'eval (:symbol (reval/check '(let [{:or {x (eval 1)}} {}] x))))
      ":or defaults are code")
  (is (= 'new (:symbol (reval/check '(let [new inc] (new 1)))))
      "special forms cannot be shadowed by a local"))

(deftest literals-and-metadata
  (is (nil? (reval/check '[1 "s" :k \a nil true 1.5])))
  (is (nil? (reval/check (read-string "(re-find #\"a+\" \"caab\")"))))
  (is (= 'os/sh (:symbol (reval/check (read-string "^{:x (os/sh)} [1]"))))
      "metadata on a collection literal is evaluated, so it is checked")
  (is (= 'eval (:symbol (reval/check '(-> 1 (case 2 eval)))))
      "threading is expanded before checking, so a threaded case result is code"))

(deftest every-allowlisted-symbol-resolves
  (doseq [sym (reval/allowed-symbols)
          :when (namespace sym)]
    (is (some? (resolve sym)) (str sym))))

(deftest add-checkpoints-places-checks
  (let [c 'chk]
    (is (= '(do (chk) (recur (do (chk) (inc x)))) (reval/add-checkpoints '(recur (inc x)) c)))
    (is (= '(fn [a] (chk) a) (reval/add-checkpoints '(fn [a] a) c)))
    (is (= '(fn f ([] (chk) 1) ([a] (chk) a)) (reval/add-checkpoints '(fn f ([] 1) ([a] a)) c)))
    (is (= '(do (chk) (f x)) (reval/add-checkpoints '(f x) c)))
    (is (= '(quote (f x)) (reval/add-checkpoints '(quote (f x)) c)))
    (is (= '(do (chk) (while true (chk))) (reval/add-checkpoints '(while true) c)))
    (is (= '(do (chk) (case x (a b) 1 2)) (reval/add-checkpoints '(case x (a b) 1 2) c)))))

(defn- stop-ms
  "Starts code in a scope/future, closes the scope once it is running, and
   returns [outcome ms-to-close]."
  [code]
  (let [s (scope/open) started (promise) out (promise)]
    (scope/future
      (deliver out (err/try* (reval/eval-subset code {:started started})
                             (catch :all _ :stopped)))
      (deliver started false))
    (wait/deref started 3000 :none)
    (scope/sleep 20)
    (let [t0 (text/now-ms)]
      (scope/close! s 3000)
      [(wait/deref out 3000 :none) (- (text/now-ms) t0)])))

(deftest checkpoints-make-loops-cancellable
  (doseq [loop-code ["(loop [] (recur))" "(while true)" "(dotimes [_ 1000000000])"
                     "(doseq [_ (range)])" "((fn spin [] (spin)))"
                     "(dorun (for [x (range) :when false] x))" "(-> true while)"
                     "(-> (doseq [_ (range)]) identity)"
                     "(let [while inc] (-> true clojure.core/while))"
                     "(let [while inc] (-> true (clojure.core/while)))"
                     "(let [doseq inc x 1] (-> [x (range)] clojure.core/doseq))"
                     "(-> 1 ((fn [_] (loop [] (recur)))))"
                     "(cond-> 1 ((fn [] (loop [] (recur)))) inc)"
                     "(let [case (fn [& xs] 1)] (case 0 (loop [] (recur)) 1))"]]
    (let [[outcome ms] (stop-ms (str "(deliver (:started env) true) " loop-code))]
      (is (= :stopped outcome) loop-code)
      (is (< ms 200) (str loop-code " stopped " ms " ms after close!")))))

(deftest scoping-table
  (testing "allowed: the name is bound where it is used, or is data"
    (doseq [code ["(fn eval [] (eval))" "(letfn [(eval [] 1)] (eval))" "(loop [eval 1] (eval))"
                  "(doseq [eval [1]] eval)" "(fn [x] (case x eval 1))" "(try 1 (catch :all eval (eval 1)))"
                  "(as-> 1 eval (eval))" "(when-let [eval nil] (eval))" "(let [[a & eval] [1]] (eval))"
                  "(let [{eval :a} {}] (eval))" "(let [{:keys [eval]} {}] (eval))"
                  "(let [{:strs [eval]} {}] eval)" "(clojure.core/let [x 1] x)"
                  "(attractor.rt.json/read \"1\")" "#(+ % 1)" "(fn [x] (x))" "(symbol \"eval\")"
                  "(try 1 (catch :errors e 2) (finally 3))"
                  "(->> (for [x [1 2]] x) (into []))"
                  "(-> true while)" "(-> [x [1]] doseq)" "(cond-> 1 (let [a true] a) inc)"]]
      (is (nil? (reval/check (read-string code))) code)))
  (testing "rejected: the first symbol outside the subset"
    (doseq [[code sym] [["(fn [] (eval 1))" 'eval]
                        ["(doseq [x [1] :let [y (eval 1)]] y)" 'eval]
                        ["(for [x [] :when (eval x)] x)" 'eval]
                        ["(fn [x] (case x 1 (eval 2)))" 'eval]
                        ["(try 1 (catch Object e 2))" 'Object]
                        ["{(eval 1) 2}" 'eval] ["#{(eval 1)}" 'eval]
                        ["(-> 1 (fn [] 2))" 'fn]
                        ["(if-some [x 1] x (eval))" 'eval]
                        ["(let [a 1 b (eval)] b)" 'eval]
                        ["(core/sleep 1)" 'core/sleep]
                        ["(clojure.core/eval 1)" 'clojure.core/eval]
                        ["(str/no-such-fn 1)" 'str/no-such-fn]
                        ["(defn f [] 1)" 'defn] ["(def x 1)" 'def]
                        ["(#'map inc [1])" 'var]
                        ["(apply eval [1])" 'eval] ["((resolve 'eval) 1)" 'resolve]
                        ["(fn [] ^{:x (eval 1)} [])" 'eval]
                        ["(.. x foo)" '..]
                        ["(fn ([] 1) ([a] (eval a)))" 'eval]
                        ["(fn [{:keys [a] :or {a (eval 1)}}] a)" 'eval]
                        ["(let [os/sh 1] 1)" 'os/sh]
                        ["(let [{:as os/sh} {}] (os/sh))" 'os/sh]
                        ["(fn os/sh [] (os/sh))" 'os/sh]
                        ["(letfn [(os/sh [] 1)] (os/sh))" 'letfn]
                        ["(as-> 1 os/sh (os/sh))" 'os/sh]
                        ["(let [.toUpperCase identity] (.toUpperCase \"a\"))" '.toUpperCase]
                        ["((fn [.toUpperCase] (.toUpperCase \"a\")) identity)" '.toUpperCase]
                        ["(let [Object. identity] (Object.))" 'Object.]
                        ["(let [{:keys [.toUpperCase]} {}] 1)" '.toUpperCase]
                        ["(fn .f [] 1)" '.f]
                        ["(-> 1 (case 2 eval))" 'eval]
                        ["(->> 1 (some-> eval))" 'eval]
                        ["(cond-> 1 (eval 2) inc)" 'eval]
                        ["(as-> 1 x (eval x))" 'eval]
                        ["(let [while inc] (-> true clojure.core/while (eval)))" 'while]
                        ["(->)" '->] ["(cond-> 1 true)" 'cond->]
                        ;; A local may not take the name of a macro or special
                        ;; form that check or add-checkpoints handles by name.
                        ["(let [case (fn [& xs] 1)] (case 0 (loop [] (recur)) 1))" 'case]
                        ["(let [while +] (while 1 2))" 'while]
                        ["(let [dotimes (fn [& xs] xs)] (dotimes [i 1] i))" 'dotimes]
                        ["(let [-> +] (-> 1 inc))" '->]
                        ["(let [. identity] .)" '.]
                        ["(let [while inc] (-> 1 while))" 'while]
                        ["(fn [case] case)" 'case] ["(fn loop [] 1)" 'loop]
                        ["(letfn [(for [] 1)] (for))" 'for]
                        ["(loop [doseq 1] doseq)" 'doseq] ["(for [while [1]] while)" 'while]
                        ["(doseq [case [1]] case)" 'case] ["(dotimes [for 1] for)" 'for]
                        ["(doseq [x [1] :let [letfn 1]] x)" 'letfn]
                        ["(as-> 1 case case)" 'case] ["(try 1 (catch :all case case))" 'case]
                        ["(let [{:keys [loop]} {}] loop)" 'loop] ["(let [[a & when] [1]] a)" 'when]
                        ["(let [{:as letfn} {}] 1)" 'letfn] ["(let [{while :a} {}] 1)" 'while]
                        ["(let [recur 1] recur)" 'recur] ["(let [some-> 1] 1)" 'some->]
                        ["(if-let [quote 1] 1 2)" 'quote] ["(when-let [fn 1] 1)" 'fn]]]
      (is (= sym (:symbol (reval/check (read-string code)))) code))))

(deftest threading-macros-keep-clojure-semantics
  (doseq [[code expected]
          [["(-> {} (assoc :a 1) (update :a inc))" {:a 2}]
           ["(->> [1 2 3] (map inc) (filter odd?))" [3]]
           ["(-> {:a {:b 1}} :a :b inc)" 2]
           ["(some-> {:a 1} :a inc)" 2]
           ["(some-> {:a 1} :b inc)" nil]
           ["(some->> [1 2] (map inc) seq vec)" [2 3]]
           ["(cond-> 1 true inc false dec)" 2]
           ["(cond->> [1 2] true (map inc))" [2 3]]
           ["(-> 1 (#(+ % 1)))" 2]
           ["(let [f inc] (-> 1 f))" 2]
           ["(as-> 1 x (inc x) (* x 2))" 4]
           ["(->> (for [x [1 2]] x) (into []))" [1 2]]
           ["(cond-> 1 (let [a true] a) inc)" 2]
           ["(-> 5 (- 1) (->> (- 10)))" 6]]]
    (is (nil? (reval/check (read-string code))) code)
    (is (= expected (reval/eval-subset code {})) code)))

(deftest evaluation-is-independent-of-the-current-namespace
  ;; eval-subset evaluates qualified forms, so it needs neither the current
  ;; namespace's aliases nor its view of clojure.core.
  (is (= '(clojure.string/upper-case (clojure.core/str "a" x))
         (subset/qualify '(str/upper-case (str "a" x)) '#{x})))
  (is (= '(attractor.rt.error/try* 1 (catch :all e (clojure.core/inc e)))
         (subset/qualify '(try 1 (catch :all e (inc e))) #{})))
  (is (= "AB" (reval/eval-subset "(str/upper-case (str \"a\" \"b\"))" {})))
  (is (nil? (reval/eval-subset "(dotimes [i 3] i)" {})))
  (is (= 1 (reval/eval-subset "(let [x 1] (try x (finally nil)))" {}))))

(defn- expand-all
  "form with every macro call expanded, at any depth; quoted forms are left alone."
  [form]
  (cond
    (and (seq? form) (seq form) (= 'quote (first form))) form
    (seq? form) (let [e (macroexpand form)]
                  (if (not= e form)
                    (expand-all e)
                    (apply list (map expand-all form))))
    (vector? form) (mapv expand-all form)
    (map? form) (into {} (map (fn [[k v]] [(expand-all k) (expand-all v)]) form))
    :else form))

(defn- symbols-in [form]
  (cond (and (seq? form) (= 'quote (first form))) []
        (symbol? form) [form]
        (coll? form) (mapcat symbols-in (if (map? form) (mapcat identity form) form))
        :else []))

(deftest allowlisted-macros-expand-inside-the-subset
  ;; One sample per allowlisted macro. The expansion may use special forms,
  ;; gensyms and private runtime helpers, but never host interop or a name
  ;; the subset excludes.
  (let [excluded '#{eval load-string load-file intern alter-var-root set! def var new .
                    in-ns ns-resolve resolve binding import require}
        samples '[(fn [a] a) (let [{:keys [a]} m [b & c] v] a) (loop [i 0] (recur i))
                  (letfn [(f [x] (g x)) (g [x] x)] (f 1)) (when a b) (when-not a b)
                  (if-not a b c) (cond a b :else c) (condp = x 1 :a :b) (case x a 1 (b c) 2 3)
                  (and a b) (or a b) (-> x (f a)) (->> x (f a)) (as-> x y (f y))
                  (some-> x f) (some->> x f) (cond-> x a f) (cond->> x a f)
                  (if-let [a b] a c) (when-let [a b] a) (if-some [a b] a c) (when-some [a b] a)
                  (when-first [a b] a) (doseq [x xs :let [y x] :when y] y) (dotimes [i n] i)
                  (while a b) (for [x xs :when x] x) (lazy-seq x) (delay x) (comment x)]]
    (is (= (set (map first samples))
           (set (keep #(when (= "clojure.core" (namespace %))
                         (when-let [m (resolve %)] (when (:macro (meta m)) (symbol (name %)))))
                      (reval/allowed-symbols))))
        "every allowlisted macro has a sample")
    (doseq [sample samples
            sym (symbols-in (expand-all sample))
            :let [n (name sym)]]
      (is (not (contains? excluded (symbol n))) (str (first sample) " expands to " sym))
      (is (not (and (> (count n) 1) (or (= \. (first n)) (= \. (last n)))))
          (str (first sample) " expands to " sym))
      (is (not (and (namespace sym) (re-find #"^[A-Z]" (namespace sym))))
          (str (first sample) " expands to " sym)))))

(defn- read-failure [f]
  (err/try* (f) nil (catch :all e (ex-data e))))

(deftest read-code-reads-every-form-or-rejects
  (is (= [1 '(+ 2 3) :k] (reval/read-code "1 (+ 2 3) :k")))
  (is (= [] (reval/read-code "")))
  (is (= [] (reval/read-code " ;; only a comment\n")))
  (is (= ['(inc 1)] (reval/read-code "#_(eval 1) (inc 1)")))
  (testing "unbalanced or trailing input is an error, never dropped"
    (doseq [code ["1)) (+ 1 2)" "1) (+ 1 2" "(+ 1" "1 ]" ")"]]
      (is (= :read-error (:category (read-failure #(reval/read-code code)))) code)
      (is (= :read-error (:category (read-failure #(reval/eval-subset code {})))) code)))
  (testing "read-eval is off"
    (is (= :read-error (:category (read-failure #(reval/read-code "#=(+ 1 2)")))))
    (is (= :read-error (:category (read-failure #(reval/eval-subset "#=(+ 1 2)" {})))))))

(deftest read-errors-keep-the-reader-message
  (let [data (read-failure #(reval/read-code "(+ 1"))]
    (is (string? (:message data)))
    (is (seq (:message data)))))
