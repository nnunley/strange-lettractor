(ns conformance.env-test
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.env :as env]
            [attractor.rt.fs :as fs]))

(deftest getenv-missing-is-blank-or-nil
  (let [v (env/getenv "RT_ENV_TEST_NEVER_SET_ANYWHERE")]
    (is (or (nil? v) (= "" v)))))

(deftest setenv-overlay-visible-to-getenv
  (let [name "RT_ENV_TEST_OVERLAY_VISIBLE_7f3a"]
    (env/setenv! name "overlay-value")
    (is (= "overlay-value" (env/getenv name)))
    (is (= "overlay-value" (get (env/env-overlay) name)))
    (env/setenv! name "second")
    (is (= "second" (env/getenv name)))))

(deftest cwd-is-the-working-directory
  (let [dir (env/cwd)]
    (is (string? dir))
    (is (fs/exists? dir))
    (is (= (fs/canonical-path dir) (fs/canonical-path "."))))
  )
