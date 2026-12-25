#import <Foundation/Foundation.h>
NS_ASSUME_NONNULL_BEGIN
/// Local capture only. Calls occur on the diagnostics serial queue, outside a crash.
@interface NativeCrashCapture : NSObject
+ (BOOL)installAtPath:(NSString *)path metadata:(NSDictionary<NSString *, id> *)metadata;
+ (NSArray<NSDictionary<NSString *, id> *> *)pendingAtPath:(NSString *)path;
+ (void)acknowledge:(NSString *)identifier atPath:(NSString *)path;
@end
NS_ASSUME_NONNULL_END
