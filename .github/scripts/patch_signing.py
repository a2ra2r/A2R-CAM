import re
f = 'app/build.gradle'
s = open(f, encoding='utf-8').read()
cfg = (
    '    signingConfigs {\n'
    '        a2r {\n'
    '            storeFile file(System.getenv("A2R_KS"))\n'
    '            storeType "pkcs12"\n'
    '            storePassword System.getenv("A2R_KS_PW")\n'
    '            keyAlias "a2r"\n'
    '            keyPassword System.getenv("A2R_KS_PW")\n'
    '            v1SigningEnabled true\n'
    '            v2SigningEnabled true\n'
    '        }\n'
    '    }\n\n')
assert s.count('    buildTypes {') == 1, 'buildTypes block not found'
s = s.replace('    buildTypes {', cfg + '    buildTypes {', 1)
s, n = re.subn(r'signingConfig\s+signingConfigs\.debug', 'signingConfig signingConfigs.a2r', s)
assert n == 1, 'release signingConfig line not found'
open(f, 'w', encoding='utf-8').write(s)
print(s)
