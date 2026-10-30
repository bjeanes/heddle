;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at https://mozilla.org/MPL/2.0/.

(ns heddle.fetched
  "Copies of fetched files on the host. See \"Terms\" and \"Paths\" in
  DESIGN.md."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [heddle.log :as log]
            [heddle.paths :as paths]
            [heddle.pool :as pool]
            [heddle.process :as process]
            [heddle.spec :as spec]
            [heddle.translate :as translate])
  (:import (java.io File)
           (java.util UUID)
           (java.util.zip CRC32)))

(defn- repo-key
  "The repo's directory name and a hash of its path, which tells apart repos
  with the same name."
  [repo]
  (let [file (.getAbsoluteFile (io/file repo))
        crc (CRC32.)]
    (.update crc (.getBytes (str file) "UTF-8"))
    (str (.getName file) "-" (format "%08x" (.getValue crc)))))

(defn- unusable
  "Why `value`, read from an environment variable, can't be the cache root, or
  nil if it can."
  [value]
  (cond (nil? value) "isn't set"
        (= "" value) "is empty"
        (not (str/starts-with? value "/")) (str "is a relative path, " (pr-str value))))

(defn- chosen-root
  "The directory that the config's `cache` table chooses, under :root. `dir`
  is the directory holding the config, which a relative `path` is resolved
  against. `getenv` looks up an environment variable.

  If `env` names a variable that is unset, empty or relative, or `xdg` finds
  neither $XDG_CACHE_HOME nor $HOME usable, the cache goes in the system's temp
  directory instead. :warning then says why."
  [config dir getenv]
  (let [{:strs [env path xdg]} (get config "cache")
        tmpdir (System/getProperty "java.io.tmpdir")
        fall-back (fn [why]
                    {:root tmpdir
                     :warning (str "The config's cache " why ". "
                                   "Fetched files are cached in " tmpdir " instead.")})]
    (cond
      path {:root (if (str/starts-with? path "/") path (paths/client-path dir path))}

      xdg
      (let [cache-home (getenv "XDG_CACHE_HOME")
            home (getenv "HOME")]
        (cond
          (not (unusable cache-home)) {:root cache-home}
          (not (unusable home)) {:root (str (str/replace home #"/+$" "") "/.cache")}
          :else (fall-back (str "follows XDG, but $XDG_CACHE_HOME " (unusable cache-home)
                                " and $HOME " (unusable home)))))

      env
      (let [value (getenv env)]
        (if-let [problem (unusable value)]
          (fall-back (str "names $" env ", which " problem))
          {:root value}))

      :else {:root tmpdir})))

(defn- repo-dir
  "The repo's own directory in `root`, which other repos' caches may share,
  with any symlinks resolved."
  [root repo]
  (.getCanonicalPath (io/file root "heddle" (repo-key repo))))

(defn cache-root
  "The directory holding the cache of the repo at `repo` under :root, and any
  :warning about the config's `cache` table, as `chosen-root` describes for the
  config in `dir`.

  Since any of them can name a directory that other repos use too, the repo's
  cache is `heddle/<repo>-<hash>` inside it. Clients such as Neovim resolve
  symlinks in the paths of the files they open. So, this resolves them in the
  directory's path too. Otherwise, the URIs of the copies they open wouldn't
  fall under it."
  [config dir repo getenv]
  (update (chosen-root config dir getenv) :root repo-dir repo))

(def marker-name
  "The file in the repo's cache directory that holds the repo's path."
  ".heddle-repo")

(defn- part-of
  "A file of its own beside `target`, to write and then rename over it."
  ^File [target]
  (io/file (str target "." (subs (str (UUID/randomUUID)) 0 8) ".part")))

(defn mark-repo!
  "Writes the path of `repo` to the `marker-name` file in its cache directory
  `root`, unless it's there already. A client that opens a copy of a fetched
  file can then find the repo the copy belongs to. Returns nil, or why it
  couldn't."
  [root repo]
  (let [marker (io/file root marker-name)
        text (str repo "\n")
        part (part-of marker)]
    (try
      (when-not (and (.exists marker) (= text (slurp marker)))
        (.mkdirs (io/file root))
        (spit part text)
        (when-not (.renameTo part marker)
          (str "couldn't move " part " into place")))
      (catch Exception e
        (ex-message e))
      (finally
        (.delete part)))))

(defn- read-into
  "Runs `command` in `dir` and writes its stdout to `target`, which is only
  created or replaced if the command succeeds within `timeout-ms`. Returns nil,
  or why it failed.

  Since other proxies may be reading or fetching `target` at the same time,
  each call writes to a `.part` file of its own and renames it over `target`."
  [command dir ^File target timeout-ms]
  (let [part (part-of target)]
    (try
      (.mkdirs (.getParentFile target))
      (let [{:keys [exit timed-out output]} (process/run command dir {:stdout part :timeout-ms timeout-ms})]
        (cond
          timed-out
          (str (pr-str command) " didn't finish within " (process/duration timeout-ms))

          (not (zero? exit))
          (str (pr-str command) " exited with " exit
               (when-not (str/blank? output) (str ": " (str/trim output))))

          (not (and (.setReadOnly part) (.renameTo part target)))
          (str "couldn't move " part " into place")))
      (catch Exception e
        (ex-message e))
      (finally
        (.delete part)))))

(def ^:private reads-at-once 6) ; for each backend

(defn fetching
  "The state a backend keeps for `fetch!`, to merge into it."
  []
  {:fetches (atom {})
   :reads (pool/pool reads-at-once)})

(defn- copy-of ^File [{:keys! [spec]} file]
  (io/file (str (:cache spec) file)))

(defn- claim!
  "The promise of `file`'s copy by the backend, and whether this call claimed
  it. The caller that claims a file must copy it with `fetch-one!`."
  [{:keys [fetches]} file]
  (let [mine (promise)
        [old] (swap-vals! fetches #(cond-> % (not (contains? % file)) (assoc file mine)))]
    (if-let [theirs (get old file)]
      [theirs false]
      [mine true])))

(defn- fetch-one!
  "Copies `file` into the backend's cache, then delivers `done` with nil, or
  with why it couldn't, and returns the same. If the copy fails, the backend
  drops its claim on the file, so that the next fetch tries again."
  [{:keys! [spec backend-id fetches read-timeout-ms] :as backend} file done]
  (let [problem (try
                  (if-let [command (spec/command spec "read" {:backend-id backend-id :file file})]
                    (read-into command (:dir spec) (copy-of backend file) read-timeout-ms)
                    "the runner has no read template")
                  (catch Exception e
                    (ex-message e)))]
    (when problem
      (swap! fetches dissoc file))
    (deliver done problem)
    problem))

(defn- refresh! [{:keys [backend-id] :as backend} file done]
  (when-let [problem (fetch-one! backend file done)]
    (log/info "couldn't refresh" file "from" backend-id "-" problem)))

(defn fetch!
  "Copies each of `files`, as server paths, into the backend's cache unless the
  backend has copied it already. `backend` has its :spec (see heddle.spec), its
  :backend-id, how long each `read` may take in :read-timeout-ms, and what
  `fetching` returns: an atom under :fetches of a map from each file it has
  claimed to a promise of its copy (see `claim!`), and the pool under :reads
  that runs at most `reads-at-once` of the runner's `read` commands at once.

  Since the cache outlives the backend, a copy left by an earlier one is
  replaced in case the file has changed. Until then, this uses the earlier
  copy instead of waiting. If it can't be replaced, the earlier copy stays as
  it was and this logs why. Files with no copy are read before any copies are
  replaced.

  If another call is copying a file that has no copy yet, this waits for it.
  The runner's `read` command runs in the scope's directory, as `start` does.
  Returns a map of each file that couldn't be copied to why."
  [{:keys [reads] :as backend} files]
  (let [claims (vec (for [file (distinct files)
                          :let [[done mine?] (claim! backend file)]]
                      {:file file
                       :done done
                       :mine? mine?
                       :copied? (.exists (copy-of backend file))}))]
    (doseq [{:keys [file done mine? copied?]} claims
            :when mine?]
      (pool/submit! reads (not copied?) (if copied?
                                          #(refresh! backend file done)
                                          #(fetch-one! backend file done))))
    (into {}
          (for [{:keys [file done copied?]} claims
                :when (not copied?)
                :let [problem @done]
                :when problem]
            [file problem]))))

(defn to-client!
  "Translates the payload `v` from the backend `b` for the client, after
  fetching any files it refers to that only the backend can see. If a file
  can't be fetched, it is logged. The payload still refers to its copy in the
  cache."
  [{:keys! [spec backend-id] :as b} v]
  (doseq [[file problem] (fetch! b (translate/fetched-files spec v))]
    (log/info "couldn't fetch" file "from" backend-id "-" problem))
  (translate/to-client spec v))
