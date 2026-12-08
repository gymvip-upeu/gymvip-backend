package com.gymvip.service;

/** Pure calculation on recorded points. Does not mutate balances or promise rewards. */
public final class LoyaltyProgress {
    private LoyaltyProgress() {}
    public record Progress(String policyVersion,String derivedTier,boolean registeredTierMatches,int floorPoints,Integer nextLevelPoints,int remainingPoints,int basisPoints) {}
    public static Progress calculate(int lifetimePoints,String registeredTier){
        if(lifetimePoints<0)throw new IllegalArgumentException("El acumulado no puede ser negativo.");
        int floor=lifetimePoints>=2000?2000:lifetimePoints>=500?500:0;
        Integer next=lifetimePoints>=2000?null:lifetimePoints>=500?2000:500;
        String tier=floor==2000?"BLACK_VIP":floor==500?"ORO":"BRONCE";
        int basis=next==null?10000:(int)((long)(lifetimePoints-floor)*10000/(next-floor));
        return new Progress("LOYALTY_LEVELS_V1",tier,tier.equals(registeredTier),floor,next,next==null?0:next-lifetimePoints,basis);
    }
}
