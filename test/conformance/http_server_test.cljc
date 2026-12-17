(ns conformance.http-server-test
  "HTTP server contract through attractor.rt.http-server, over loopback with
   attractor.rt.http as the client. Ports come from harness.ports, so they
   stay out of the OS ephemeral range."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [harness.ports :as ports]
            [attractor.rt.error :as err]
            [attractor.rt.io :as rio]
            [attractor.rt.scope :as scope]
            [attractor.rt.text :as text]
            [attractor.rt.wait :as wait]
            [attractor.rt.http :as rhttp]
            [attractor.rt.http-server :as server]))

(defn- url [port path] (str "http://127.0.0.1:" port path))

(defn- failure
  "The error (f) throws, or nil."
  [f]
  (err/try* (f) nil (catch :all e e)))

(defn- refused?
  "True when nothing answers on port."
  [port]
  (some? (failure #(rhttp/request {:url (url port "/") :timeout {:connect 1 :request 1}}))))

(defn- start-retrying!
  "start! on port, retried for up to 2 s while the bind fails (the OS may
   take a moment to release a port). Returns [handle attempts]."
  [handler port]
  (let [deadline (+ (text/now-ms) 2000)]
    (loop [attempt 1]
      (let [outcome (err/try* (server/start! handler {:host "127.0.0.1" :port port})
                              (catch :all e (if (< (text/now-ms) deadline) ::retry (throw e))))]
        (if (= ::retry outcome)
          (do (scope/sleep 50) (recur (inc attempt)))
          [outcome attempt])))))

(deftest serves-ring-response
  (let [seen (atom []) port (ports/fixture-port)
        handle (server/start! (fn [req]
                                (swap! seen conj req)
                                {:status 201 :headers {"X-Reply" "yes"} :body (str "got " (:body req))})
                              {:host "127.0.0.1" :port port})]
    (try
      (is (= port (:port handle)))
      (let [get-r (rhttp/request {:method :get :url (url port "/items?a=1&b=two")
                                  :headers {"X-Custom-Header" "Hi"}})
            post-r (rhttp/request {:method :post :url (url port "/items?q=z") :body "héllo"
                                   :headers {"Content-Type" "text/plain"}})
            [get-req post-req] @seen]
        (testing "response map: status, headers, body"
          (is (= 201 (:status get-r)))
          (is (= "yes" (get (:headers get-r) "x-reply")))
          (is (= "got " (str (:body get-r))))
          (is (= "got héllo" (str (:body post-r)))))
        (testing "request map"
          (is (= :get (:request-method get-req)))
          (is (= "/items?a=1&b=two" (:uri get-req)))
          (is (= "/items" (:path get-req)))
          (is (= "a=1&b=two" (:query-string get-req)))
          (is (= "" (:body get-req)))
          (is (= "Hi" (get (:headers get-req) "x-custom-header")))
          (is (every? #(= % (str/lower-case %)) (keys (:headers get-req))))
          (is (= :post (:request-method post-req)))
          (is (= "q=z" (:query-string post-req)))
          (is (string? (:body post-req)))
          (is (= "héllo" (:body post-req)))
          (is (= "text/plain" (get (:headers post-req) "content-type")))))
      (finally ((:stop! handle))))))

(deftest streams-lazy-seq-per-element
  (let [release (promise) second-realised (atom false) port (ports/fixture-port)
        body (fn []
               (lazy-seq
                 (cons "data: one\n\n"
                       (lazy-seq
                         (deref release 10000 nil)
                         (reset! second-realised true)
                         (list "data: two\n\n")))))
        handle (server/start! (fn [_] {:status 200 :headers {"Content-Type" "text/event-stream"} :body (body)})
                              {:host "127.0.0.1" :port port})]
    (try
      (let [r (rhttp/request {:url (url port "/events") :as :stream :timeout {:connect 5 :request 5 :stream_read 15}})
            lines (rio/line-seq (:body r))
            first-line (scope/future (first lines))]
        (try
          (is (= 200 (:status r)))
          (is (= "data: one" (wait/deref first-line 5000 :not-flushed))
              "the first element reaches the client on its own")
          (is (false? @second-realised) "the second element is not realised yet")
          (deliver release true)
          (is (= ["data: one" "" "data: two" ""] (vec lines)))
          (is (true? @second-realised))
          (finally (rio/close (:body r)))))
      (finally (deliver release true) ((:stop! handle))))))

(deftest stop-releases-port
  (let [port (ports/fixture-port) handler (fn [_] {:status 200 :body "up"})
        first-handle (server/start! handler {:host "127.0.0.1" :port port})]
    (is (= "up" (str (:body (rhttp/request {:url (url port "/")})))))
    (testing "a second server on a held port fails at start!"
      (is (some? (failure #(server/start! handler {:host "127.0.0.1" :port port})))))
    ((:stop! first-handle))
    (is (nil? (wait/deref (scope/future (server/wait first-handle)) 5000 :still-serving)))
    (is (refused? port))
    (let [[second-handle attempts] (start-retrying! handler port)]
      (try
        (println (str "stop-releases-port: second start! took " attempts " attempt(s)"))
        (is (= "up" (str (:body (rhttp/request {:url (url port "/")})))))
        (finally ((:stop! second-handle)))))))

(deftest closing-the-caller-scope-stops-the-server
  (let [port (ports/fixture-port)
        caller (scope/open)
        handle (server/start! (fn [_] {:status 200 :body "up"}) {:host "127.0.0.1" :port port})]
    (is (= "up" (str (:body (rhttp/request {:url (url port "/")})))))
    (scope/close! caller 10000)
    (is (nil? (wait/deref (scope/future (server/wait handle)) 5000 :still-serving)))
    (is (refused? port))
    (is (false? (scope/cancelled?)) "the test thread's own scope is untouched")))
