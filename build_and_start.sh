set -e
./build.sh
cd backend
java -jar target/uberjar/runthis-0.1.0-SNAPSHOT-standalone.jar
