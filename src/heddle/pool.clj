;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at https://mozilla.org/MPL/2.0/.

(ns heddle.pool
  "Runs jobs in the background, at most a fixed number at once. Jobs that a
  caller is waiting for run before those it isn't. A pool starts a thread for
  each job it runs at once, up to its size, and those threads end once there
  are no jobs left."
  (:require [heddle.log :as log]))

(defn pool
  "A pool that runs at most `size` jobs at once."
  [size]
  {:size size
   :state (atom {:urgent [] :later [] :workers 0})})

(defn- take-job
  "The state without its next job, or with one worker fewer if there's no job
  left for it."
  [{:keys [urgent later] :as state}]
  (cond
    (seq urgent) (update state :urgent subvec 1)
    (seq later) (update state :later subvec 1)
    :else (update state :workers dec)))

(defn- work! [{:keys [state]}]
  (loop []
    (let [[{:keys [urgent later]}] (swap-vals! state take-job)]
      (when-let [job (or (first urgent) (first later))]
        (try
          (job)
          (catch Exception e
            (log/info "a background job failed:" (ex-message e))))
        (recur)))))

(defn submit!
  "Runs `job`, a function of no arguments, once the pool has room for it.
  An `urgent?` job runs before any that aren't."
  [{:keys [size state] :as pool} urgent? job]
  (let [[old] (swap-vals! state #(cond-> (update % (if urgent? :urgent :later) conj job)
                                   (< (:workers %) size) (update :workers inc)))]
    (when (< (:workers old) size)
      (future (work! pool)))
    nil))
