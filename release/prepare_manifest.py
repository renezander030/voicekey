import sys
import xml.etree.ElementTree as ET
from pathlib import Path

source, destination = map(Path, sys.argv[1:])
android = 'http://schemas.android.com/apk/res/android'
ET.register_namespace('android', android)
tree = ET.parse(source)
manifest = tree.getroot()
name = f'{{{android}}}name'
update_permissions = {
    'android.permission.ACCESS_NETWORK_STATE',
    'android.permission.RECEIVE_BOOT_COMPLETED',
    'android.permission.REQUEST_INSTALL_PACKAGES',
    'android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION',
    'android.permission.POST_NOTIFICATIONS',
}
for permission in manifest.findall('uses-permission'):
    if permission.get(name) in update_permissions:
        manifest.remove(permission)
app = manifest.find('application')
for component in list(app):
    if component.get(name) in {'.UpdateJob', '.UpdateReceiver'}:
        app.remove(component)
tree.write(destination, encoding='utf-8', xml_declaration=True)
