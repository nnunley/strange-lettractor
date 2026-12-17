(ns harness.portability
  "Portability debt scan. Reads source as text and reports, per namespace,
   direct uses of let-go host namespaces, raw catch-alls and let-go
   clojure.core extras. Pure over {:path :text} maps. The text helpers are
   shared with the layout lint. Debt is reported, never a test failure."
  (:require [clojure.string :as str]))

(def host-namespaces '#{os io json http net async bencode hash math term syscall})

(defn skip-string [s i]
  (loop [i (inc i)]
    (cond (>= i (count s)) i
          (= \\ (nth s i)) (recur (+ i 2))
          (= \" (nth s i)) (inc i)
          :else (recur (inc i)))))

(defn code-only
  "`content` with string literals, comments and character literals blanked
   out, so scans see code and not prose or data."
  [content]
  (let [n (count content)]
    ;; `from` is the start of the pending run of ordinary characters, copied
    ;; in one piece when a special character ends it.
    (loop [i 0 from 0 out []]
      (if (>= i n)
        (apply str (conj out (subs content from n)))
        (let [c (nth content i)]
          (cond
            (= \" c) (let [j (skip-string content i)]
                       (recur j j (conj out (subs content from i) " ")))
            (= \; c) (let [j (or (str/index-of content "\n" i) n)]
                       (recur j j (conj out (subs content from i))))
            (= \\ c) (let [j (min n (+ i 2))]
                        (recur j j (conj out (subs content from i) " ")))
            :else (recur (inc i) from out)))))))

(defn read-token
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

(defn- ns-form-of-code [code]
  (let [m (re-find #"(?:^|\n)\(ns[\s^]" code)
        at (when m (str/index-of code "(ns" (if (str/starts-with? m "\n") (str/index-of code m) 0)))]
    (if at (first (read-token code at)) "")))

(defn ns-form-text
  "Text of the first top-level `(ns ...)` form, wherever it sits after
   headers or comments; \"\" when there is none."
  [content]
  (ns-form-of-code (code-only content)))

(defn- file-ns-of [ns-form]
  (some-> (re-find #"\(ns\s+(?:\^\S+\s+)*([^\s()]+)" ns-form) second symbol))

(defn- hosts-of [ns-form]
  (->> (re-seq #"\[([A-Za-z][A-Za-z0-9.\-]*)[\s\]]" ns-form)
       (map (comp symbol second))
       (filter host-namespaces)
       set))

(defn- extras-of [code]
  (->> (re-seq #"(?:\(|core/)(?:core/)?(sleep|scope-[a-z!?-]+|read-bytes|bytes|base64-[a-z]+|now)[\s)]"
               (str code " "))
       (map (comp symbol second))
       set))

(defn- catches-of [code]
  (count (re-seq #"\((?:catch|thrown\?)\s+Object[\s)]" code)))

(defn file-ns
  "Symbol named by the file's `(ns ...)` form, or nil."
  [content]
  (file-ns-of (ns-form-text content)))

(defn host-requires
  "Set of host namespace symbols required in the ns form of `content`."
  [content]
  (hosts-of (ns-form-text content)))

(defn core-extras
  "Set of let-go clojure.core extras (`sleep`, `scope-*`, `read-bytes`,
   `bytes`, `base64-*`, `now`) called in `content`, bare or as `core/x`."
  [content]
  (extras-of (code-only content)))

(defn raw-catches
  "Number of `(catch Object` and `(thrown? Object` forms in the code of `content`."
  [content]
  (catches-of (code-only content)))

(defn scan
  "Namespace symbol -> {:host-requires #{sym} :raw-catches n :core-extras #{sym}}
   for the {:path :text} files that carry any portability debt."
  [files]
  (into (sorted-map)
        (keep (fn [{:keys [path text]}]
                (let [code (code-only text)
                      ns-form (ns-form-of-code code)
                      hosts (hosts-of ns-form)
                      n (catches-of code)
                      extras (extras-of code)]
                  (when (or (seq hosts) (pos? n) (seq extras))
                    [(or (file-ns-of ns-form) (symbol path))
                     {:host-requires hosts :raw-catches n :core-extras extras}]))))
        files))

(defn reportable-path?
  "True for a Clojure source path (relative to src/) the report covers:
   everything except the runtime layer under attractor/rt/."
  [relative]
  (and (boolean (re-find #"\.(lg|cljc|clj)$" relative))
       (not (str/starts-with? relative "attractor/rt/"))))

(defn- names [syms] (str/join " " (sort (map str syms))))

(defn report-text
  "Human-readable report of a `scan` result: namespace, kind, items, totals."
  [debt]
  (let [section (fn [[ns-sym {:keys [host-requires raw-catches core-extras]}]]
                  (concat [(str ns-sym)]
                          (when (seq host-requires) [(str "  host requires: " (names host-requires))])
                          (when (pos? raw-catches) [(str "  raw catch-alls: " raw-catches)])
                          (when (seq core-extras) [(str "  core extras: " (names core-extras))])))
        vals* (vals debt)]
    (str/join "\n"
              (concat (mapcat section debt)
                      [(str (count debt) " namespaces with debt; "
                            (reduce + (map (comp count :host-requires) vals*)) " host requires, "
                            (reduce + (map :raw-catches vals*)) " raw catch-alls, "
                            (reduce + (map (comp count :core-extras) vals*)) " core extras")]))))
