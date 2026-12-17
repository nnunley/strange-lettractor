(ns conformance.layout-lint-test
  "Polices the runtime layer's layout by reading source files as text:
   reader conditionals live only in fronts, fronts list feature keys in a
   fixed order, portable implementations are host-free, and application
   code requires no host namespaces."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [attractor.rt.fs :as fs]
            [attractor.rt.dialect]))

(def fronts
  "Capability fronts. Each later task appends the front it creates."
  '[attractor.rt.fs attractor.rt.error attractor.rt.text attractor.rt.math])

(def host-namespaces '#{os io json http net async bencode hash math term syscall})
(def feature-order [:lg :jolt :jank :clj :default])
(def ^:private feature-position (zipmap feature-order (range)))

(def pending-host-requires
  "Application namespace -> host namespaces it still requires. Each
   migration task removes its entries; the test fails on missing and stale ones."
  '{attractor.agent #{io json os}
   attractor.agents.claude #{io json os}
   attractor.agents.codex #{os}
   attractor.auth #{hash io json net os}
   attractor.capture #{io os}
   attractor.cli #{http io os}
   attractor.co-learning #{hash io json os}
   attractor.codex.framing #{io json}
   attractor.codex.transport #{io json os}
   attractor.composition #{io os}
   attractor.console.line #{async io term}
   attractor.console.session #{io os}
   attractor.console.tui #{async term}
   attractor.context #{io json os}
   attractor.context-discovery #{http io json}
   attractor.context-management #{json}
   attractor.conversations #{io os syscall}
   attractor.credentials #{hash os}
   attractor.credentials.anthropic #{json}
   attractor.credentials.google #{io json os}
   attractor.development-planner #{json}
   attractor.development-workflow #{json}
   attractor.dotenv #{io os}
   attractor.engine #{io json math os}
   attractor.evaluator #{io json os}
   attractor.execution #{io os}
   attractor.fan-in-llm #{math}
   attractor.graphviz #{io os}
   attractor.handlers #{io os}
   attractor.harness #{io json os}
   attractor.hub #{async os}
   attractor.hub-http #{json}
   attractor.interviewer #{async term}
   attractor.llm #{http io json math os}
   attractor.manifests #{hash}
   attractor.mcp #{hash http io json os}
   attractor.mcp-client #{http json}
   attractor.model-review #{json}
   attractor.nrepl-client #{bencode net}
   attractor.nrepl-server #{bencode net}
   attractor.operation-owner #{async}
   attractor.patch #{io os}
   attractor.pipeline #{os}
   attractor.providers #{io os}
   attractor.refiner #{json}
   attractor.repair #{io json os}
   attractor.repair-worker #{io json os}
   attractor.review-packet #{io json os}
   attractor.schema.resources #{io}
   attractor.schema.trusted-metas #{json}
   attractor.server #{http json os}
   attractor.skill-eval #{hash io os}
   attractor.skills #{hash io os}
   attractor.status #{json}
   attractor.task-runner #{io os}
   attractor.tool-hooks #{io json}
   attractor.tools #{io os}
   attractor.workflow #{hash io os}})

(defn- source-files
  "Relative paths (under src/) of every Clojure source file."
  []
  (filter #(re-find #"\.(lg|cljc|clj)$" %) (fs/ls-tree "src")))

(defn- text [relative] (fs/slurp (str "src/" relative)))

(defn- skip-string [s i]
  (loop [i (inc i)]
    (cond (>= i (count s)) i
          (= \\ (nth s i)) (recur (+ i 2))
          (= \" (nth s i)) (inc i)
          :else (recur (inc i)))))

(defn- code-only
  "`content` with string literals, comments and character literals blanked
   out, so scans see code and not prose or data."
  [content]
  (let [n (count content)]
    (loop [i 0 out []]
      (if (>= i n)
        (apply str out)
        (let [c (nth content i)]
          (cond
            (= \" c) (let [j (skip-string content i)] (recur j (conj out " ")))
            (= \; c) (let [j (or (str/index-of content "\n" i) n)] (recur j out))
            (= \\ c) (recur (+ i 2) (conj out " "))
            :else (recur (inc i) (conj out c))))))))

(defn- front-path? [relative]
  (boolean (re-matches #"attractor/rt/[^/]+\.cljc" relative)))

(defn file-ns [content]
  (some-> (re-find #"\(ns\s+(?:\^\S+\s+)*([^\s()]+)" content) second symbol))

(defn- read-token
  "[token next-index] for the token or balanced form starting at i."
  [s i]
  (let [c (nth s i)]
    (cond
      (= \" c) (let [j (skip-string s i)] [(subs s i j) j])
      (contains? #{\( \[ \{} c)
      (loop [j (inc i) depth 1]
        (let [d (nth s j)]
          (cond (= \" d) (recur (skip-string s j) depth)
                (contains? #{\( \[ \{} d) (recur (inc j) (inc depth))
                (contains? #{\) \] \}} d) (if (= 1 depth) [(subs s i (inc j)) (inc j)] (recur (inc j) (dec depth)))
                :else (recur (inc j) depth))))
      :else (loop [j i]
              (if (or (>= j (count s)) (re-find #"[\s()\[\]{}]" (str (nth s j))))
                [(subs s i j) j]
                (recur (inc j)))))))

(defn- ns-form-text
  "Text of the first top-level `(ns ...)` form, wherever it sits after
   headers or comments; \"\" when there is none."
  [content]
  (let [code (code-only content)
        m (re-find #"(?:^|\n)\(ns[\s^]" code)
        at (when m (str/index-of code "(ns" (if (str/starts-with? m "\n") (str/index-of code m) 0)))]
    (if at (first (read-token code at)) "")))

(defn host-requires
  "Set of host namespace symbols required in the ns form of `content`."
  [content]
  (->> (re-seq #"\[([A-Za-z][A-Za-z0-9.\-]*)[\s\]]" (ns-form-text content))
       (map (comp symbol second))
       (filter host-namespaces)
       set))

(defn host-requires-by-ns
  "Namespace symbol -> host requires, for application code (src/ minus
   src/attractor/rt/) that requires any."
  []
  (into (sorted-map)
        (keep (fn [relative]
                (when-not (str/starts-with? relative "attractor/rt/")
                  (let [content (text relative)
                        hosts (host-requires content)]
                    (when (seq hosts) [(file-ns content) hosts])))))
        (source-files)))

(defn conditional-clauses
  "For each `#?(...)` in `content`, its [key-string value-string] pairs in order."
  [content]
  (loop [from 0 out []]
    (if-let [at (str/index-of content "#?(" from)]
      (let [[_ end] (read-token content (+ at 2))
            body (subs content (+ at 3) (dec end))
            tokens (loop [i 0 acc []]
                     (cond (>= i (count body)) acc
                           (re-find #"\s" (str (nth body i))) (recur (inc i) acc)
                           :else (let [[t j] (read-token body i)] (recur j (conj acc t)))))]
        (recur end (conj out (mapv vec (partition 2 tokens)))))
      out)))

(deftest reader-conditionals-only-in-fronts
  (let [offenders (for [relative (source-files)
                        :when (and (not (front-path? relative))
                                   (str/includes? (code-only (text relative)) "#?"))]
                    relative)]
    (is (empty? offenders) (str "reader conditional outside a front: " (vec offenders)))))

(defn front-problems
  "Problems with the reader conditionals of a front, as strings."
  [relative content]
  (concat
    (for [clauses (conditional-clauses content)
          :let [ks (map (comp keyword #(subs % 1) first) clauses)
                positions (map #(get feature-position % -1) ks)]
          problem [(when-not (every? #(not= -1 %) positions)
                     (str relative " has an unknown feature key: " (vec ks)))
                   (when-not (= positions (sort positions))
                     (str relative " feature keys out of order: " (vec ks)))
                   (when-not (= (count ks) (count (set ks)))
                     (str relative " repeats a feature key: " (vec ks)))]
          :when problem]
      problem)
    (for [clauses (conditional-clauses content)
          [k v] clauses
          :when (and (= ":default" k)
                     (not (re-find #"^\[?attractor\.rt\.impl\.portable\." v)))]
      (str relative " :default names a non-portable namespace: " v))))

(defn portable-problems
  "Problems with a portable implementation's source, as strings."
  [relative raw]
  (let [content (code-only raw)]
    (remove nil?
      [(when (str/includes? content "#?") (str relative " has a reader conditional"))
       (when (seq (host-requires raw)) (str relative " requires a host namespace"))
       (when (re-find #"(?:^|[^\w.\-])[A-Z][A-Za-z0-9]*/[A-Za-z]" content)
         (str relative " uses host interop (Class/member)"))
       (when (re-find #"\(\.[A-Za-z-]" content) (str relative " uses host interop (.method)"))
       (when (re-find #"\((?:sleep|scope-[a-z!?-]+|read-bytes|bytes|base64-[a-z]+|now)[\s)]" content)
         (str relative " calls a let-go clojure.core extra"))])))

(deftest front-clauses-ordered-and-known
  (is (empty? (mapcat #(front-problems % (text %)) (filter front-path? (source-files))))))

(deftest default-clause-names-only-portable
  (is (empty? (mapcat #(front-problems % (text %)) (filter front-path? (source-files))))))

(deftest portable-impls-are-host-free
  (is (empty? (mapcat #(portable-problems % (text %))
                      (filter #(str/starts-with? % "attractor/rt/impl/portable/") (source-files))))))

(deftest app-code-requires-no-host-namespaces
  (let [actual (host-requires-by-ns)
        missing (into (sorted-map) (remove (fn [[k v]] (= v (get pending-host-requires k))) actual))
        stale (into (sorted-map) (remove (fn [[k v]] (= v (get actual k))) pending-host-requires))]
    (is (empty? missing) (str "host requires not in pending-host-requires: " missing))
    (is (empty? stale) (str "stale pending-host-requires entries (already migrated): " stale))))

(deftest lint-helpers-detect-violations
  (testing "a header before the ns form does not hide host requires"
    (is (= '#{os json} (host-requires ";; header\n;; (ns decoy [io :as io])\n(ns foo (:require [os :as os]\n [json :as json]))\n(defn f [])")))
    (is (= '#{os} (host-requires "#!/usr/bin/env lg\n(ns ^:x foo \"doc (\" (:require [os]))")))
    (is (= #{} (host-requires "(ns foo (:require [clojure.string :as str]))\n(defn f [] [os :as os])"))))
  (testing "front clause rules"
    (is (empty? (front-problems "f.cljc" "(ns f (:require #?(:lg [a :as b] :default [attractor.rt.impl.portable.f :as b])))")))
    (is (some #(str/includes? % "non-portable")
              (front-problems "f.cljc" "#?(:lg [a] :default [attractor.rt.impl.lg.f :as i])")))
    (is (some #(str/includes? % "out of order")
              (front-problems "f.cljc" "#?(:default [attractor.rt.impl.portable.f] :lg [a])")))
    (is (some #(str/includes? % "unknown feature key")
              (front-problems "f.cljc" "#?(:cljs [a] :lg [b])")))
    (is (some #(str/includes? % "repeats")
              (front-problems "f.cljc" "#?(:lg [a] :lg [b])"))))
  (testing "portable implementation rules"
    (is (empty? (portable-problems "p.lg" "(ns p (:require [clojure.string :as str]))\n(defn f [x] (str/trim x))")))
    (is (some #(str/includes? % "Class/member") (portable-problems "p.lg" "(ns p)\n(defn f [] (Math/abs -1))")))
    (is (some #(str/includes? % ".method") (portable-problems "p.lg" "(ns p)\n(defn f [x] (.length x))")))
    (is (some #(str/includes? % "host namespace") (portable-problems "p.lg" ";; h\n(ns p (:require [os :as os]))")))
    (is (some #(str/includes? % "reader conditional") (portable-problems "p.lg" "(ns p)\n(def x #?(:lg 1))")))
    (is (some #(str/includes? % "extra") (portable-problems "p.lg" "(ns p)\n(defn f [] (sleep 10))")))))
