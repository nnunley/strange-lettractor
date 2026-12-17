(ns conformance.layout-lint-test
  "Polices the runtime layer's layout by reading source files as text:
   reader conditionals live only in fronts, fronts list feature keys in a
   fixed order, and portable implementations are host-free. Portability debt
   in application code is reported by harness.portability, not enforced."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [attractor.rt.fs :as fs]
            [harness.portability :refer [code-only read-token host-requires
                                         core-extras]]
            [attractor.rt.dialect]))

(def fronts
  "Capability fronts. Each later task appends the front it creates."
  '[attractor.rt.fs attractor.rt.error attractor.rt.text attractor.rt.math
    attractor.rt.env attractor.rt.proc attractor.rt.io attractor.rt.json
    attractor.rt.scope attractor.rt.wait attractor.rt.http attractor.rt.http-server
    attractor.rt.net attractor.rt.term attractor.rt.eval])

(def feature-order [:lg :jolt :jank :clj :default])
(def ^:private feature-position (zipmap feature-order (range)))

(defn- source-files
  "Relative paths (under src/) of every Clojure source file."
  []
  (filter #(re-find #"\.(lg|cljc|clj)$" %) (fs/ls-tree "src")))

(defn- text [relative] (fs/slurp (str "src/" relative)))

(defn- front-path? [relative]
  (boolean (re-matches #"attractor/rt/[^/]+\.cljc" relative)))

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

(defn- front-files [] (filter front-path? (source-files)))

(defn- portable-files []
  (filter #(str/starts-with? % "attractor/rt/impl/portable/") (source-files)))

(deftest file-sets-are-not-empty
  ;; Every lint below passes vacuously over an empty file set (fs/ls-tree
  ;; returns nothing when listing fails), so pin that each set is populated.
  (is (seq (source-files)) "no source files under src/")
  (is (seq (front-files)) "no fronts found")
  (is (seq (portable-files)) "no portable implementations found")
  (is (seq (mapcat #(conditional-clauses (text %)) (front-files)))
      "no reader-conditional clause found in any front"))

(deftest reader-conditionals-only-in-fronts
  (is (seq (source-files)))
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
       (when (seq (core-extras raw))
         (str relative " calls a let-go clojure.core extra"))])))

(deftest front-clauses-ordered-and-known
  (is (seq (mapcat #(conditional-clauses (text %)) (front-files))))
  (is (empty? (mapcat #(front-problems % (text %)) (front-files)))))

(deftest default-clause-names-only-portable
  (is (seq (mapcat #(conditional-clauses (text %)) (front-files))))
  (is (empty? (mapcat #(front-problems % (text %)) (front-files)))))

(deftest portable-impls-are-host-free
  (is (seq (portable-files)))
  (is (empty? (mapcat #(portable-problems % (text %)) (portable-files)))))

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
