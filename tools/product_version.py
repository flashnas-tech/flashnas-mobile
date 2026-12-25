"""One public version; native build identifiers are derived, never counters."""
import re


def validate_version(version):
    if not isinstance(version, str) or not re.fullmatch(r'(0|[1-9][0-9]*)\.[0-9]\.[0-9]', version):
        raise ValueError('版本须为 A.B.C，次版本和修订版本为 0–9')
    return version


def native_build_number(version, platform):
    validate_version(version)
    if platform == 'ios':
        return version
    if platform != 'android':
        raise ValueError('Unsupported native version platform')
    major, minor, patch = map(int, version.split('.'))
    code = major * 100 + minor * 10 + patch
    if not 1 <= code <= 2100000000:
        raise ValueError('版本超出 Android versionCode 范围')
    return code
