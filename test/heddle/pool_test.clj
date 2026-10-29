;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at https://mozilla.org/MPL/2.0/.

(ns heddle.pool-test
  (:require [clojure.test :refer [deftest is testing]]
            [heddle.fake-backend :refer [eventually]]
            [heddle.pool :as pool]))

(defn- blocked-jobs
  "`n` jobs that each add their index to the atom `started`, wait for
  `release`, then add their index to the atom `finished`."
  [n started finished release]
  (for [i (range n)]
    (fn []
      (swap! started conj i)
      (deref release 2000 nil)
      (swap! finished conj i))))

(deftest running-jobs
  (let [p (pool/pool 3)
        started (atom [])
        finished (atom #{})
        release (promise)]
    (run! #(pool/submit! p false %) (blocked-jobs 10 started finished release))
    (testing "runs no more than its size at once"
      (is (eventually #(= 3 (count @started))))
      (Thread/sleep 100)
      (is (= 3 (count @started)) "and starts no more while they run"))
    (testing "runs the rest as room frees up"
      (deliver release true)
      (is (eventually #(= (set (range 10)) @finished))))
    (testing "ends its threads once there's nothing left to do"
      (is (eventually #(zero? (:workers @(:state p))))))))

(deftest submitting-as-the-last-worker-ends
  (let [p (pool/pool 1)
        run-next (fn [_]
                   (let [ran (promise)]
                     (pool/submit! p false #(deliver ran true))
                     (deref ran 2000 false)))]
    (is (every? run-next (range 200))
        "runs a job submitted while its only worker is finding nothing left to do")
    (is (eventually #(zero? (:workers @(:state p)))))))

(deftest urgent-jobs
  (let [p (pool/pool 1)
        started (atom [])
        release (promise)
        ran (atom [])]
    (pool/submit! p false #(do (swap! started conj :first) (deref release 2000 nil)))
    (is (eventually #(= [:first] @started)))
    (pool/submit! p false #(swap! ran conj :later))
    (pool/submit! p true #(swap! ran conj :urgent))
    (deliver release true)
    (is (eventually #(= [:urgent :later] @ran)) "run before those that aren't")))

(deftest a-failing-job
  (let [p (pool/pool 1)
        ran (promise)]
    (pool/submit! p false #(throw (ex-info "boom" {})))
    (pool/submit! p false #(deliver ran true))
    (is (= true (deref ran 2000 :timeout)) "doesn't stop the jobs after it")))
