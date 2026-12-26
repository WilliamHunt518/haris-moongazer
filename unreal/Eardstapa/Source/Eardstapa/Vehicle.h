#pragma once

#include "Attitude.h"
#include "CoreMinimal.h"
#include "Foresight.h"
#include "GameFramework/Actor.h"
#include "Helicopter.h"
#include "Vehicle.generated.h"

class APlace;
class FClock;
class AWake;
class UStaticMeshComponent;

/**
 * A drone, truck or boat, that glides to where HARIS last had it. The actor itself stays level: what leans is the body under it,
 * as FAttitude says.
 */
UCLASS()
class AVehicle : public AActor
{
	GENERATED_BODY()

public:
	AVehicle();
	virtual void Tick(float DeltaSeconds) override;
	virtual void EndPlay(const EEndPlayReason::Type Reason) override;

	/** As often as one likes: it is built anew only when it becomes something else. Model is `model` in docs/companion.md. */
	void Shape(const FString& Kind, const FString& Model = FString());
	/** HARIS had it there at that moment of the mission, that many metres above the ground. Roll, right side down, is only known of a jet that somebody flies. */
	void MoveTo(const FVector& Where, double Yaw, double Height, double Time, const TOptional<double>& Roll = TOptional<double>());

	/** Somebody flies it from this window, holding this: it is shown where that takes it, without waiting for HARIS (FForesight). */
	void Steer(const FSticks& Sticks, const Handling::FLimits& Limits);
	/** No longer: it goes gently back to where HARIS has it. */
	void LetGo() { bSteered = false; }
	/** A wingman of that one, or of nobody. Shown as much ahead of HARIS as that one is, or it would seem to have fallen back. */
	void Beside(AVehicle* One);
	/** For a picture that HARIS keeps: exactly where HARIS has it, until this is called again with false. */
	void Truly(bool bIs);

	/** Whether it was moving, and at this later moment would be where it was: then HARIS was probably asked before it had moved it. */
	bool WouldStop(const FVector& Where, double Time) const { return News.Num() > 1 && Time > News.Last().Time && FVector::Dist2D(Where, News.Last().At) < 1 && FVector::Dist2D(News.Last().At, News.Last(1).At) > 50; }

	/** What says which moment is shown. */
	void Keep(const TSharedPtr<FClock>& Time) { Clock = Time; }

	/** Flies beside the one that somebody flies by hand: a small light on its back shows it. */
	void SetWingman(bool bIs);
	bool IsWingman() const { return Marker && Marker->IsVisible(); }

	/** Has a cockpit of its own for whoever flies or drives it: a helicopter, a rescue boat or a pickup. */
	bool IsCrewed() const { return bCrewed; }

	/** What it stands on: a ground vehicle tilts with the slope, and the water shows where a boat goes that somebody drives. */
	void Stand(const APlace* On);
	FRotator Slope() const { return Lie; }

	/** The lights at the ends of a drone's arms: red on its left, green on its right and white behind, on when it is dark. */
	void SetNight(bool bNight);
	bool IsNight() const { return bDark; }

	/** A searchlight under a drone, this many degrees below level, the way it points; 0 for off. */
	void SetSearchlight(double Down);

	FVector Going() const { return Pace; }       // centimetres a second
	/** Over the ground, in metres a second of the mission's time, which may run a little slower than ours. */
	double Fast() const { return News.Num() > 1 ? FVector::Dist2D(News[0].At, News[1].At) / 100 / FMath::Max(0.01, News[1].Time - News[0].Time) : 0; }
	double Swinging() const { return Swing; }    // degrees a second, clockwise
	FRotator Lean() const { return Attitude.Lean(); }
	FAttitude::EKind Kind() const { return What; }
	/** The solid blades of a drone. Its own first-person camera leaves them out: so near, only their blur is seen. */
	const TArray<TObjectPtr<UStaticMeshComponent>>& Solid() const { return Blades; }

private:
	/** In metres from the middle of the drone, or for the others from the ground under it; X is forwards and Y to the right. */
	UStaticMeshComponent* Part(const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn = FRotator::ZeroRotator);
	UStaticMeshComponent* Rod(const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour);

	UPROPERTY()
	TObjectPtr<USceneComponent> Body;

	UPROPERTY()
	TArray<TObjectPtr<UStaticMeshComponent>> Blades; // of a drone: the rotors, two of which turn the other way
	Helicopter::FTurning Rotors;                     // of a helicopter; the parts belong to this actor

	UPROPERTY()
	TArray<TObjectPtr<USceneComponent>> Lights;      // for the night
	UPROPERTY()
	TObjectPtr<class USpotLightComponent> Searchlight;
	UPROPERTY()
	TObjectPtr<UStaticMeshComponent> Marker;

	FString Built;      // what it is now
	bool bDark = false;
	bool bCrewed = false;
	TWeakObjectPtr<const APlace> Ground;
	UPROPERTY()
	TObjectPtr<AWake> Wake;
	FRotator Lie = FRotator::ZeroRotator;
	FAttitude Attitude;
	FAttitude::EKind What = FAttitude::Ground;
	FVector Pace = FVector::ZeroVector;
	double Swing = 0;
	struct FNews { double Time; FVector At; double Yaw; TOptional<double> Roll; double Came; double Height; };
	FMotion Told() const;                // what the last news says
	FTransform True, Seen;               // where HARIS has it, and where it is shown
	TUniquePtr<FForesight> Foresight;    // while it is steered, and until it is back
	bool bSteered = false;
	double Share = 0;                    // how much of what is foreseen is shown
	TWeakObjectPtr<AVehicle> Leader;
	TArray<FNews> News; // from the one that is shown on
	TSharedPtr<FClock> Clock;
	double Usual = 0;   // how far it goes from one news to the next, in centimetres
};
