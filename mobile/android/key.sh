export JAVA_HOME="/Users/francoissoudant/Library/Java/JavaVirtualMachines/jbr-17.0.14/Contents/Home"
MDP=$(openssl rand -base64 18 | tr -d '/+=')
"$JAVA_HOME/bin/keytool" -genkeypair -keystore saintex-release.jks -alias saintex \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass "$MDP" -keypass "$MDP" -dname "CN=Saintex"
cat > keystore.properties <<EOF
storeFile=saintex-release.jks
storePassword=$MDP
keyAlias=saintex
keyPassword=$MDP
EOF
