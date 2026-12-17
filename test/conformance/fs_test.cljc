(ns conformance.fs-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [attractor.rt.fs :as fs]
            #?(:lg [os :as os])))

(defn- sh
  "Runs a command, returning {:exit :out}. Host-specific until rt.proc lands."
  [& args]
  #?(:lg (apply os/sh args)))

(defn- scratch-dir [label]
  (let [dir (str (fs/temp-dir) "/rt-fs-" label "-" (System/currentTimeMillis))]
    (fs/mkdirs dir)
    dir))

(defn- touch! [path timestamp]
  (is (= 0 (:exit (sh "/usr/bin/touch" "-d" timestamp path)))))

(deftest stat-mtime-orders-sub-second
  (let [dir (scratch-dir "mtime")
        a (str dir "/a") b (str dir "/b")]
    (fs/spit a "a")
    (fs/spit b "b")
    (touch! a "2026-01-01T00:00:00.100")
    (touch! b "2026-01-01T00:00:00.120")
    (let [ma (:mtime-ns (fs/stat a)) mb (:mtime-ns (fs/stat b))]
      (is (< ma mb))
      (is (= 20000000 (- mb ma))))))

(deftest stat-mtime-agrees-with-the-system-stat-tool
  (let [dir (scratch-dir "epoch")
        path (str dir "/f")]
    (fs/spit path "x")
    (touch! path "2026-06-15T12:34:56.250")
    (let [flags (if (= "darwin" (fs/os-name)) ["-f" "%m"] ["-c" "%Y"])
          out (:out (apply sh "/usr/bin/stat" (concat flags ["--" path])))
          seconds (parse-long (str/trim (str out)))
          ns (:mtime-ns (fs/stat path))]
      (is (= seconds (quot ns 1000000000)))
      (is (= 250000000 (rem ns 1000000000))))))

(deftest stat-reports-name-size-and-dir
  (let [dir (scratch-dir "shape")
        path (str dir "/file.txt")]
    (fs/spit path "héllo")
    (let [s (fs/stat path)]
      (is (= "file.txt" (:name s)))
      (is (= 6 (:size s)))
      (is (false? (:dir? s)))
      (is (integer? (:mtime-ns s))))
    (is (true? (:dir? (fs/stat dir))))))

(deftest stat-missing-is-nil
  (is (nil? (fs/stat (str (fs/temp-dir) "/rt-fs-definitely-missing-path")))))

(deftest spit-append-appends
  (let [path (str (scratch-dir "append") "/log")]
    (fs/spit path "one")
    (fs/spit path "-two" :append true)
    (is (= "one-two" (fs/slurp path)))
    (fs/spit path "fresh")
    (is (= "fresh" (fs/slurp path)))))

(deftest ls-returns-names
  (let [dir (scratch-dir "ls")]
    (fs/spit (str dir "/b.txt") "b")
    (fs/spit (str dir "/a.txt") "a")
    (fs/mkdirs (str dir "/sub"))
    (let [names (fs/ls dir)]
      (is (vector? names))
      (is (= ["a.txt" "b.txt" "sub"] (vec (sort names)))))))

(deftest mkdirs-exists-and-delete
  (let [dir (scratch-dir "tree")
        nested (str dir "/x/y/z")
        file (str nested "/f")]
    (fs/mkdirs nested)
    (is (fs/exists? nested))
    (fs/spit file "1")
    (is (fs/exists? file))
    (fs/delete file)
    (is (not (fs/exists? file)))))

(deftest rename-moves-a-file
  (let [dir (scratch-dir "rename")
        from (str dir "/from") to (str dir "/to")]
    (fs/spit from "payload")
    (fs/rename from to)
    (is (not (fs/exists? from)))
    (is (= "payload" (fs/slurp to)))))

(deftest canonical-path-resolves-dot-segments
  (let [dir (scratch-dir "canon")]
    (fs/mkdirs (str dir "/a"))
    (is (= (fs/canonical-path dir) (fs/canonical-path (str dir "/a/..")))))
  )

(deftest ls-tree-lists-relative-sorted-files
  (let [dir (scratch-dir "tree2")]
    (fs/mkdirs (str dir "/d"))
    (fs/spit (str dir "/d/z") "z")
    (fs/spit (str dir "/a") "a")
    (is (= ["a" "d/z"] (vec (fs/ls-tree dir))))))

(deftest host-descriptors-are-non-blank-strings
  (doseq [v [(fs/os-name) (fs/arch) (fs/hostname) (fs/temp-dir)]]
    (is (and (string? v) (not (str/blank? v))))))

(deftest stat-mtime-handles-a-whole-second-and-winter-offset
  (let [path (str (scratch-dir "whole") "/f")]
    (fs/spit path "x")
    (touch! path "2026-01-15T03:04:05")
    (let [flags (if (= "darwin" (fs/os-name)) ["-f" "%m"] ["-c" "%Y"])
          seconds (parse-long (str/trim (str (:out (apply sh "/usr/bin/stat" (concat flags ["--" path]))))))
          ns (:mtime-ns (fs/stat path))]
      (is (= seconds (quot ns 1000000000)))
      (is (zero? (rem ns 1000000000))))))
