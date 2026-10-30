;; This Source Code Form is subject to the terms of the Mozilla Public
;; License, v. 2.0. If a copy of the MPL was not distributed with this
;; file, You can obtain one at https://mozilla.org/MPL/2.0/.

(ns heddle.fetched-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [heddle.config :as config]
            [heddle.fake-backend :refer [eventually]]
            [heddle.fetched :as fetched]
            [heddle.log :as log])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- temp-dir []
  (str (Files/createTempDirectory "heddle-test" (into-array FileAttribute []))))

(defn- backend
  "A backend whose runner's `read` template is `read`, or which has none if
  it's nil. The template runs in a directory of its own."
  [read]
  (let [dir (temp-dir)]
    (merge {:spec {:slot ["s" "."]
                   :repo dir
                   :dir dir
                   :root "/src"
                   :paths {"." "/src"}
                   :cache (temp-dir)
                   :templates (cond-> {"start" ["s"]} read (assoc "read" read))
                   :cfg {}}
            :backend-id "heddle-1"
            :read-timeout-ms 10000}
           (fetched/fetching))))

(defn- cache-of [b]
  (get-in b [:spec :cache]))

(def ^:private cat-file ["cat" "{read:file}"])

(defn- gated-cat
  "A `read` template that waits for the file `gate` to exist, then prints the
  file and adds its path to the file `log`."
  [gate log]
  ["sh" "-c" "while [ ! -e \"$1\" ]; do sleep 0.01; done; echo \"$0\" >> \"$2\"; cat \"$0\""
   "{read:file}" gate log])

(defn- restarted
  "A new backend in place of `b`, sharing its cache."
  [b]
  (merge b {:backend-id "heddle-2"} (fetched/fetching)))

(defn- cache-root
  "The cache root that a config with `cache` chooses for the repo /code/shop,
  with `env` as the environment."
  [cache env]
  (fetched/cache-root (config/parse (str "cache = " cache "\n")) "/code/shop" "/code/shop" env))

(def ^:private tmpdir (System/getProperty "java.io.tmpdir"))

(defn- shop-in
  "The directory for a repo named shop in the shared directory `dir`, given
  the CRC-32 of the repo's path. On macOS, /var, /etc and the temp directory
  are reached through symlinks."
  ([dir] (shop-in dir "d886e229"))
  ([dir crc] (.getCanonicalPath (io/file dir "heddle" (str "shop-" crc)))))

(deftest cache-roots
  (testing "default to the system's temp directory"
    (is (= {:root (shop-in tmpdir)} (fetched/cache-root (config/parse "") "/code/shop" "/code/shop" {}))))
  (testing "tell apart repos with the same name in a shared directory"
    (is (= {:root (shop-in tmpdir "a1955834")} (fetched/cache-root (config/parse "") "/other/shop" "/other/shop" {}))))
  (testing "tell apart repos that share a config outside them"
    (is (= {:root (shop-in tmpdir "a1955834")} (fetched/cache-root (config/parse "") "/code/shop" "/other/shop" {}))))
  (testing "can be read from an environment variable"
    (is (= {:root (shop-in "/home/me/.cache")}
           (cache-root "{ env = 'XDG_CACHE_HOME' }" {"XDG_CACHE_HOME" "/home/me/.cache"}))))
  (testing "fall back to the temp directory, with a warning, if the variable is unusable"
    (is (= {:root (shop-in tmpdir)
            :warning (str "The config's cache names $XDG_CACHE_HOME, which isn't set. "
                          "Fetched files are cached in " tmpdir " instead.")}
           (cache-root "{ env = 'XDG_CACHE_HOME' }" {})))
    (is (str/includes? (:warning (cache-root "{ env = 'XDG_CACHE_HOME' }" {"XDG_CACHE_HOME" ""}))
                       "which is empty"))
    (is (str/includes? (:warning (cache-root "{ env = 'XDG_CACHE_HOME' }" {"XDG_CACHE_HOME" "cache"}))
                       "which is a relative path, \"cache\"")))
  (testing "can follow the XDG spec, preferring $XDG_CACHE_HOME"
    (is (= {:root (shop-in "/home/me/.xdg")}
           (cache-root "{ xdg = true }" {"XDG_CACHE_HOME" "/home/me/.xdg" "HOME" "/home/me"}))))
  (testing "can follow the XDG spec, using $HOME/.cache if $XDG_CACHE_HOME is unusable"
    (is (= {:root (shop-in "/home/me/.cache")} (cache-root "{ xdg = true }" {"HOME" "/home/me"})))
    (is (= {:root (shop-in "/home/me/.cache")}
           (cache-root "{ xdg = true }" {"XDG_CACHE_HOME" "cache" "HOME" "/home/me"})))
    (is (= {:root (shop-in "/home/me/.cache")} (cache-root "{ xdg = true }" {"HOME" "/home/me/"}))))
  (testing "fall back to the temp directory, with a warning, if XDG finds no usable directory"
    (is (= {:root (shop-in tmpdir)
            :warning (str "The config's cache follows XDG, but $XDG_CACHE_HOME isn't set "
                          "and $HOME is empty. Fetched files are cached in " tmpdir " instead.")}
           (cache-root "{ xdg = true }" {"HOME" ""})))
    (is (str/includes? (:warning (cache-root "{ xdg = true }" {"HOME" "me"}))
                       "and $HOME is a relative path, \"me\"")))
  (testing "can be an absolute path"
    (is (= {:root (shop-in "/var/cache")} (cache-root "{ path = '/var/cache' }" {}))))
  (testing "can be a path relative to the config's directory"
    (is (= {:root (shop-in "/code/shop/.cache")} (cache-root "{ path = '.cache' }" {})))
    (is (= {:root (shop-in "/code/shop")} (cache-root "{ path = '.' }" {})))
    (is (= {:root (shop-in "/etc/heddle/.cache")}
           (fetched/cache-root (config/parse "cache = { path = '.cache' }") "/etc/heddle" "/code/shop" {}))))
  (testing "tell apart repos that share a config with a path"
    (is (= {:root (shop-in "/etc/heddle/.cache" "a1955834")}
           (fetched/cache-root (config/parse "cache = { path = '.cache' }") "/etc/heddle" "/other/shop" {}))))
  (testing "resolve symlinks, even in directories that don't exist yet"
    (let [real (temp-dir)
          link (str (temp-dir) "/link")]
      (Files/createSymbolicLink (.toPath (io/file link)) (.toPath (io/file real)) (into-array FileAttribute []))
      (is (= {:root (str (.getCanonicalPath (io/file real)) "/heddle/shop-d886e229")}
             (cache-root (str "{ path = '" link "' }") {}))))))

(deftest marking-the-repo
  (let [root (str (temp-dir) "/heddle/shop-d886e229")
        marker (io/file root fetched/marker-name)]
    (testing "writes the repo's path, making the cache directory if need be"
      (is (nil? (fetched/mark-repo! root "/code/shop")))
      (is (= "/code/shop\n" (slurp marker))))
    (testing "replaces a path that differs"
      (spit marker "/elsewhere\n")
      (is (nil? (fetched/mark-repo! root "/code/shop")))
      (is (= "/code/shop\n" (slurp marker))))
    (testing "says why it couldn't"
      (let [file (str (temp-dir) "/file")]
        (spit file "")
        (is (some? (fetched/mark-repo! (str file "/heddle") "/code/shop")))))))

(deftest fetching
  (let [server (temp-dir)
        file (str server "/lib/my gem/x.rb")
        b (backend cat-file)
        copy (io/file (str (cache-of b) file))]
    (io/make-parents file)
    (spit file "puts '😀'\n")
    (testing "copies the file with the runner's read, read-only"
      (is (= {} (fetched/fetch! b [file])))
      (is (= "puts '😀'\n" (slurp copy)))
      (is (not (.canWrite copy))))
    (testing "doesn't read a file again once the backend has fetched it"
      (spit file "changed\n")
      (is (= {} (fetched/fetch! b [file])))
      (is (= "puts '😀'\n" (slurp copy))))
    (testing "replaces a copy left by an earlier backend the first time"
      (is (= {} (fetched/fetch! (restarted b) [file])))
      (is (eventually #(= "changed\n" (slurp copy))))
      (is (not (.canWrite copy))))
    (testing "reports a failed read and leaves nothing in the cache"
      (let [gone (str server "/gone.rb")
            failures (fetched/fetch! b [gone file])]
        (is (= #{gone} (set (keys failures))))
        (is (str/includes? (get failures gone) "exited with 1"))
        (is (str/includes? (get failures gone) "No such file"))
        (is (= ["lib"] (vec (.list (io/file (str (cache-of b) server)))))
            "no copy of gone.rb, partial or otherwise")))))

(deftest failing-to-refresh
  (let [server (temp-dir)
        file (str server "/x.rb")
        b (backend cat-file)
        copy (io/file (str (cache-of b) file))]
    (spit file "old\n")
    (fetched/fetch! b [file])
    (.delete (io/file file))
    (let [b (restarted b)
          logged (atom [])
          previous-writer (log/set-writer! #(swap! logged conj %))]
      (try
        (testing "logs the failure but keeps the earlier copy"
          (is (= {} (fetched/fetch! b [file])))
          (is (eventually #(seq @logged)))
          (is (str/includes? (first @logged) (str "couldn't refresh " file " from heddle-2")))
          (is (= "old\n" (slurp copy)))
          (is (= ["x.rb"] (vec (.list (.getParentFile copy))))))
        (testing "tries again next time"
          (spit file "new\n")
          (is (= {} (fetched/fetch! b [file])))
          (is (eventually #(= "new\n" (slurp copy)))))
        (finally
          (log/set-writer! previous-writer))))))

(deftest refreshing-a-copy-in-the-background
  (let [server (temp-dir)
        file (str server "/x.rb")
        gate (str server "/gate")
        reads (str server "/reads")
        b (backend (gated-cat gate reads))
        copy (io/file (str (cache-of b) file))]
    (io/make-parents copy)
    (spit copy "old\n")
    (spit file "new\n")
    (testing "uses the copy already in the cache straight away"
      (is (= {} (fetched/fetch! b [file])))
      (is (= "old\n" (slurp copy))))
    (testing "replaces it once, however often it's asked for meanwhile"
      (is (= {} (fetched/fetch! b [file file])))
      (spit gate "")
      (is (eventually #(= "new\n" (slurp copy))))
      (is (= {} (fetched/fetch! b [file])))
      (is (= (str file "\n") (slurp reads))))))

(deftest fetching-a-file-that-is-being-fetched
  (let [server (temp-dir)
        file (str server "/x.rb")
        gate (str server "/gate")
        reads (str server "/reads")
        b (backend (gated-cat gate reads))
        first-fetch (future (fetched/fetch! b [file]))]
    (spit file "x\n")
    (is (eventually #(contains? @(:fetches b) file)))
    (let [second-fetch (future (fetched/fetch! b [file]))]
      (testing "waits for the copy"
        (is (= :waiting (deref second-fetch 100 :waiting))))
      (spit gate "")
      (testing "without reading the file again"
        (is (= {} (deref first-fetch 2000 :timeout)))
        (is (= {} (deref second-fetch 2000 :timeout)))
        (is (= "x\n" (slurp (str (cache-of b) file))))
        (is (= (str file "\n") (slurp reads)))))))

(deftest translating-for-the-client
  (let [server (temp-dir)
        file (str server "/x.rb")
        b (backend cat-file)
        copy (str (cache-of b) file)]
    (spit file "x\n")
    (testing "rewrites a file only the backend can see to its copy, after fetching it"
      (is (= {"uri" (str "file://" copy)} (fetched/to-client! b {"uri" (str "file://" file)})))
      (is (= "x\n" (slurp copy))))
    (testing "translates paths as heddle.translate does"
      (is (= {"uri" (str "file://" (get-in b [:spec :repo]) "/a.rb")}
             (fetched/to-client! b {"uri" "file:///src/a.rb"}))))))

(deftest reading-from-the-scope
  (let [b (backend ["pwd" "-P"])]
    (fetched/fetch! b ["/usr/x.rb"])
    (is (= (str (.getCanonicalPath (io/file (get-in b [:spec :dir]))) "\n")
           (slurp (str (cache-of b) "/usr/x.rb"))))))

(deftest fetching-without-a-usable-read
  (testing "a runner without a read template"
    (is (= {"/usr/x.rb" "the runner has no read template"}
           (fetched/fetch! (backend nil) ["/usr/x.rb"]))))
  (testing "a read command that can't start"
    (let [b (backend ["heddle-no-such-program" "{read:file}"])
          failures (fetched/fetch! b ["/usr/x.rb"])]
      (is (str/includes? (get failures "/usr/x.rb") "heddle-no-such-program"))
      (is (not (.exists (io/file (str (cache-of b) "/usr/x.rb")))))))
  (testing "a read command that hangs, which is killed once its time runs out"
    (let [b (assoc (backend ["sleep" "30"]) :read-timeout-ms 200)
          started (System/currentTimeMillis)
          failures (fetched/fetch! b ["/usr/x.rb"])]
      (is (= {"/usr/x.rb" "[\"sleep\" \"30\"] didn't finish within 200 ms"} failures))
      (is (< (- (System/currentTimeMillis) started) 5000))
      (is (= [] (vec (.list (io/file (str (cache-of b) "/usr"))))) "no copy, partial or otherwise"))))
